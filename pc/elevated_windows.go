package main

import (
	"bytes"
	"context"
	"encoding/binary"
	"errors"
	"io"
	"log"
	"net"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"
	"unsafe"

	winio "github.com/Microsoft/go-winio"
	"golang.org/x/sys/windows"
	"golang.org/x/sys/windows/registry"
)

// Control of administrator windows.
//
// Windows drops mouse and keyboard input that a normal program sends to a program running as
// administrator. While this is turned on for a Windows user, the sign-in service keeps a second,
// tiny copy of this program (--input) running in that user's session. Its token is the user's own
// normal one, so it is NOT an administrator, with the "UI access" mark that screen readers and
// on-screen keyboards have. All it does is pass on mouse and keyboard input from the PC program.
//
// Turning it on or off changes a value that only administrators can write, so Windows asks for one.
// The helper takes input only from a program that is byte for byte the same as itself, in the same
// session. That is a hurdle and not a wall: a harmful program that already runs in the same Windows
// account could tamper with the PC program. The settings page says so before it is turned on.
const (
	inputKey   = `SOFTWARE\PhoneRemote\Input` // one value per Windows user (SID)
	inputSize  = 40                           // one INPUT record on 64-bit Windows
	inputBatch = 512
)

var (
	pClientPID = kernel32.NewProc("GetNamedPipeClientProcessId")
	pServerPID = kernel32.NewProc("GetNamedPipeServerProcessId")
	pShellExec = shell32.NewProc("ShellExecuteExW")
)

func inputPipe(session uint32) string {
	return `\\.\pipe\PhoneRemoteInput-` + itoa(int(session))
}

func inputAllowed(sid string) bool {
	k, err := registry.OpenKey(registry.LOCAL_MACHINE, inputKey, registry.QUERY_VALUE|registry.WOW64_64KEY)
	if err != nil {
		return false
	}
	defer k.Close()
	v, _, err := k.GetIntegerValue(sid)
	return err == nil && v == 1
}

// setInputAllowed is what the copy started with administrator rights does.
func setInputAllowed(sid string, on bool) error {
	u, err := windows.StringToSid(sid)
	if err != nil {
		return err
	}
	k, _, err := registry.CreateKey(registry.LOCAL_MACHINE, inputKey, registry.SET_VALUE|registry.WOW64_64KEY)
	if err != nil {
		return err
	}
	defer k.Close()
	if on {
		return k.SetDWordValue(u.String(), 1)
	}
	if err := k.DeleteValue(u.String()); err != nil && err != registry.ErrNotExist {
		return err
	}
	return nil
}

func mySID() string {
	u, err := windows.GetCurrentProcessToken().GetTokenUser()
	if err != nil {
		return ""
	}
	return u.User.Sid.String()
}

// servicePath is the copy in Program Files, which only administrators can change.
func servicePath() string {
	d, err := windows.KnownFolderPath(windows.FOLDERID_ProgramFiles, 0)
	if err != nil {
		return ""
	}
	return filepath.Join(d, "Phone Remote", "PhoneRemoteService.exe")
}

// ---- the PC program ----

type elevatedInput struct {
	mu sync.Mutex
	c  net.Conn
}

var elevated elevatedInput

// send reports whether the helper took the records.
func (e *elevatedInput) send(p unsafe.Pointer, n int) bool {
	e.mu.Lock()
	defer e.mu.Unlock()
	if e.c == nil {
		return false
	}
	all := unsafe.Slice((*byte)(p), n*inputSize)
	for len(all) > 0 {
		k := min(len(all), inputBatch*inputSize)
		b := binary.BigEndian.AppendUint16(make([]byte, 0, 2+k), uint16(k/inputSize))
		e.c.SetWriteDeadline(time.Now().Add(time.Second))
		if _, err := e.c.Write(append(b, all[:k]...)); err != nil {
			e.c.Close()
			e.c = nil
			return false
		}
		all = all[k:]
	}
	return true
}

func (e *elevatedInput) ready() bool {
	e.mu.Lock()
	defer e.mu.Unlock()
	return e.c != nil
}

// loop keeps the PC program connected to the helper while it is turned on.
func (e *elevatedInput) loop() {
	sid, last := mySID(), ""
	for ; ; time.Sleep(2 * time.Second) {
		if !inputAllowed(sid) {
			e.set(nil)
			continue
		}
		if e.ready() {
			continue
		}
		c, err := dialInput(inputPipe(sessionID()), servicePath())
		if err != nil {
			if err.Error() != last {
				last = err.Error()
				log.Println("administrator windows:", err)
			}
			continue
		}
		last = ""
		log.Println("administrator windows: ready")
		e.set(c)
		go func() { // the helper never writes: this ends when it is gone
			io.Copy(io.Discard, c)
			e.mu.Lock()
			if e.c == c {
				e.c = nil
			}
			e.mu.Unlock()
			c.Close()
		}()
	}
}

func (e *elevatedInput) set(c net.Conn) {
	e.mu.Lock()
	defer e.mu.Unlock()
	if e.c != nil && e.c != c {
		e.c.Close()
	}
	e.c = c
}

// dialInput connects only to the installed helper, so that no other program can pose as it and read what is typed.
func dialInput(pipe, exe string) (net.Conn, error) {
	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()
	c, err := winio.DialPipeAccessImpLevel(ctx, pipe, windows.GENERIC_READ|windows.GENERIC_WRITE, winio.PipeImpLevelIdentification)
	if err != nil {
		return nil, err
	}
	p, _, err := pipePeer(c, pServerPID)
	if err == nil && !strings.EqualFold(p, exe) {
		err = errors.New("another program answered: " + p)
	}
	if err != nil {
		c.Close()
		return nil, err
	}
	return c, nil
}

// pipePeer names the program at the other end and its session.
func pipePeer(c net.Conn, which *windows.LazyProc) (string, uint32, error) {
	f, ok := c.(interface{ Fd() uintptr })
	if !ok {
		return "", 0, errors.New("no pipe")
	}
	var pid, session uint32
	if r, _, e := which.Call(f.Fd(), uintptr(unsafe.Pointer(&pid))); r == 0 {
		return "", 0, e
	}
	if err := windows.ProcessIdToSessionId(pid, &session); err != nil {
		return "", 0, err
	}
	h, err := windows.OpenProcess(windows.PROCESS_QUERY_LIMITED_INFORMATION, false, pid)
	if err != nil {
		return "", 0, err
	}
	defer windows.CloseHandle(h)
	b := make([]uint16, 32768)
	n := uint32(len(b))
	if err := windows.QueryFullProcessImageName(h, 0, &b[0], &n); err != nil {
		return "", 0, err
	}
	return windows.UTF16ToString(b[:n]), session, nil
}

func (w *win) AdminWindows() string {
	if _, err := os.Stat(servicePath()); err != nil {
		return "missing"
	}
	if !inputAllowed(mySID()) {
		return "off"
	}
	if elevated.ready() {
		return "on"
	}
	return "starting"
}

type shellExecInfo struct {
	size, mask            uint32
	hwnd                  uintptr
	verb, file, args, dir *uint16
	show                  int32
	inst, idList          uintptr
	class                 *uint16
	key                   uintptr
	hotKey                uint32
	icon                  uintptr
	process               windows.Handle
}

// SetAdminWindows lets Windows ask for an administrator, who makes the change.
func (w *win) SetAdminWindows(on bool) error {
	sid := mySID()
	if inputAllowed(sid) == on {
		return nil
	}
	word := "off"
	if on {
		word = "on"
	}
	verb, _ := windows.UTF16PtrFromString("runas")
	file, err := windows.UTF16PtrFromString(servicePath())
	if err != nil {
		return err
	}
	args, _ := windows.UTF16PtrFromString("--admin-windows " + word + " " + sid)
	x := shellExecInfo{mask: 0x40 | 0x100, verb: verb, file: file, args: args}
	x.size = uint32(unsafe.Sizeof(x))
	if r, _, e := pShellExec.Call(uintptr(unsafe.Pointer(&x))); r == 0 {
		if e == windows.ERROR_CANCELLED {
			return errors.New("Nothing was changed, because an administrator did not approve it.")
		}
		return errors.New("Windows could not ask for an administrator: " + e.Error())
	}
	if x.process != 0 {
		windows.WaitForSingleObject(x.process, 30000)
		windows.CloseHandle(x.process)
	}
	if inputAllowed(sid) != on {
		return errors.New("Windows did not save the change.")
	}
	log.Println("administrator windows turned", word)
	return nil
}

// ---- the helper ----

// runInput passes input on until the service ends it.
func runInput() error {
	exe, err := os.Executable()
	if err != nil {
		return err
	}
	return serveInput(inputPipe(sessionID()), exe)
}

func serveInput(pipe, exe string) error {
	l, err := winio.ListenPipe(pipe, &winio.PipeConfig{SecurityDescriptor: "D:P(D;;GA;;;NU)(A;;GA;;;SY)(A;;GA;;;" + mySID() + ")", InputBufferSize: 64 << 10, OutputBufferSize: 512})
	if err != nil {
		return err
	}
	defer l.Close()
	for {
		c, err := l.Accept()
		if err != nil {
			return err
		}
		go func() {
			defer c.Close()
			if sameProgram(c, exe) {
				passInput(c)
			}
		}()
	}
}

// sameProgram holds when the caller sits in this session and its file is the same as ours.
func sameProgram(c net.Conn, exe string) bool {
	p, session, err := pipePeer(c, pClientPID)
	if err != nil || session != sessionID() {
		return false
	}
	name, err := windows.UTF16PtrFromString(p)
	if err != nil {
		return false
	}
	// Nobody can write to the file while it is compared.
	h, err := windows.CreateFile(name, windows.GENERIC_READ, windows.FILE_SHARE_READ, nil, windows.OPEN_EXISTING, 0, 0)
	if err != nil {
		return false
	}
	f := os.NewFile(uintptr(h), p)
	defer f.Close()
	mine, err := os.ReadFile(exe)
	if err != nil {
		return false
	}
	theirs, err := io.ReadAll(io.LimitReader(f, int64(len(mine))+1))
	return err == nil && bytes.Equal(mine, theirs)
}

func passInput(r io.Reader) {
	held := uint32(0) // mouse buttons that are down
	defer func() {
		for _, f := range []uint32{2, 8, 0x20} {
			if held&f != 0 {
				sendNow(unsafe.Pointer(&mouseInput{flags: f * 2}), 1)
			}
		}
	}()
	var h [2]byte
	buf := make([]uint64, inputBatch*inputSize/8) // aligned as Windows wants it
	b := unsafe.Slice((*byte)(unsafe.Pointer(&buf[0])), inputBatch*inputSize)
	for {
		if _, err := io.ReadFull(r, h[:]); err != nil {
			return
		}
		n := int(binary.BigEndian.Uint16(h[:]))
		if n == 0 || n > inputBatch {
			return
		}
		if _, err := io.ReadFull(r, b[:n*inputSize]); err != nil {
			return
		}
		for i := 0; i < n; i++ {
			m := (*mouseInput)(unsafe.Pointer(&b[i*inputSize]))
			if m.typ > 1 { // mouse or keyboard, nothing else
				return
			}
			if m.typ == 0 {
				held = (held | m.flags&0x2A) &^ (m.flags & 0x54 >> 1)
			}
		}
		sendNow(unsafe.Pointer(&b[0]), n)
	}
}

// ---- the service ----

// inputHelpers starts the helper for the person at the screen, and ends it when it is turned off or they leave.
type inputHelpers struct {
	job     windows.Handle // ends the helper together with the service
	process windows.Handle
	session uint32
	sid     string
	again   time.Time
}

func (h *inputHelpers) loop(stop <-chan struct{}) {
	for {
		h.step()
		select {
		case <-stop:
			h.end()
			return
		case <-time.After(2 * time.Second):
		}
	}
}

func (h *inputHelpers) step() {
	if h.process != 0 {
		if r, _ := windows.WaitForSingleObject(h.process, 0); r == windows.WAIT_OBJECT_0 {
			var code uint32
			windows.GetExitCodeProcess(h.process, &code)
			log.Println("input helper ended with", code)
			h.end()
			h.again = time.Now().Add(15 * time.Second)
		}
	}
	id := windows.WTSGetActiveConsoleSessionId()
	var t windows.Token
	if id == 0xFFFFFFFF || windows.WTSQueryUserToken(id, &t) != nil { // nobody is signed in
		h.end()
		return
	}
	defer t.Close()
	u, err := t.GetTokenUser()
	if err != nil {
		return
	}
	sid := u.User.Sid.String()
	if !inputAllowed(sid) {
		h.end()
		return
	}
	if h.process != 0 && h.session == id && h.sid == sid || time.Now().Before(h.again) {
		return
	}
	h.end()
	if err := h.start(t, id, sid); err != nil {
		log.Println("input helper:", err)
		h.again = time.Now().Add(time.Minute)
		return
	}
	log.Println("input helper started")
}

func (h *inputHelpers) end() {
	if h.process != 0 {
		windows.TerminateProcess(h.process, 0)
		windows.WaitForSingleObject(h.process, 3000)
		windows.CloseHandle(h.process)
		h.process = 0
	}
}

func (h *inputHelpers) start(user windows.Token, session uint32, sid string) error {
	if h.job == 0 {
		j, err := windows.CreateJobObject(nil, nil)
		if err != nil {
			return err
		}
		var i windows.JOBOBJECT_EXTENDED_LIMIT_INFORMATION
		i.BasicLimitInformation.LimitFlags = windows.JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE
		if _, err := windows.SetInformationJobObject(j, windows.JobObjectExtendedLimitInformation, uintptr(unsafe.Pointer(&i)), uint32(unsafe.Sizeof(i))); err != nil {
			windows.CloseHandle(j)
			return err
		}
		h.job = j
	}
	var t windows.Token
	if err := windows.DuplicateTokenEx(user, windows.MAXIMUM_ALLOWED, nil, windows.SecurityImpersonation, windows.TokenPrimary, &t); err != nil {
		return err
	}
	defer t.Close()
	if t.IsElevated() { // UAC is off or this is the built-in administrator: nothing needs a helper, and it must not get such a token
		return errors.New("this Windows account already runs everything as administrator")
	}
	if err := markUIAccess(t); err != nil {
		return err
	}
	exe := servicePath()
	app, err := windows.UTF16PtrFromString(exe)
	if err != nil {
		return err
	}
	cmd, _ := windows.UTF16PtrFromString(`"` + exe + `" --input`)
	desk, _ := windows.UTF16PtrFromString(`winsta0\default`)
	si := &windows.StartupInfo{Desktop: desk}
	si.Cb = uint32(unsafe.Sizeof(*si))
	var pi windows.ProcessInformation
	if err := windows.CreateProcessAsUser(t, app, cmd, nil, nil, false, windows.CREATE_NO_WINDOW|windows.CREATE_SUSPENDED, nil, nil, si, &pi); err != nil {
		return err
	}
	defer windows.CloseHandle(pi.Thread)
	if err := windows.AssignProcessToJobObject(h.job, pi.Process); err != nil {
		windows.TerminateProcess(pi.Process, 1)
		windows.CloseHandle(pi.Process)
		return err
	}
	windows.ResumeThread(pi.Thread)
	h.process, h.session, h.sid = pi.Process, session, sid
	return nil
}

// markUIAccess lets the helper reach windows of any program. Its level is one step above normal,
// as Windows itself does it, so that normal programs cannot tamper with it.
func markUIAccess(t windows.Token) error {
	level, err := windows.StringToSid("S-1-16-8208")
	if err != nil {
		return err
	}
	l := windows.Tokenmandatorylabel{Label: windows.SIDAndAttributes{Sid: level, Attributes: windows.SE_GROUP_INTEGRITY}}
	if err := windows.SetTokenInformation(t, windows.TokenIntegrityLevel, (*byte)(unsafe.Pointer(&l)), l.Size()); err != nil {
		return err
	}
	yes := uint32(1)
	return windows.SetTokenInformation(t, windows.TokenUIAccess, (*byte)(unsafe.Pointer(&yes)), 4)
}
