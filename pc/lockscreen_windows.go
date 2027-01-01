package main

// The phone's mouse and keyboard on the lock screen.
//
// The lock screen is a separate desktop that only Windows itself can reach. While this is turned on for
// a Windows user, the sign-in service keeps a tiny copy of this program (--lock-input) there, but only
// as long as that user's session is locked. It passes on mouse and keyboard input from the PC program.
//
// Windows shows its dimmed permission question on the same desktop. Nothing may ever answer that one, so
// the copy looks before every single step if the session is still locked, and ends when it is not.
// Turning it on or off changes a value that only administrators can write.
import (
	"context"
	"errors"
	"io"
	"log"
	"net"
	"os"
	"sync"
	"time"
	"unsafe"

	winio "github.com/Microsoft/go-winio"
	"golang.org/x/sys/windows"
)

const lockKey = `SOFTWARE\PhoneRemote\LockInput` // one value per Windows user (SID)

func lockPipe(session uint32) string { return `\\.\pipe\PhoneRemoteLock-` + itoa(int(session)) }

// sessionLocked is 1 locked, 0 unlocked, -1 unknown.
func sessionLocked(id uint32) int {
	var p uintptr
	var n uint32
	r, _, _ := pWTSQuery.Call(0, uintptr(id), 25, uintptr(unsafe.Pointer(&p)), uintptr(unsafe.Pointer(&n)))
	if r == 0 || p == 0 {
		return -1
	}
	defer windows.WTSFreeMemory(p)
	if n < 20 {
		return -1
	}
	// WTSINFOEXW: Level, padding, then SessionId, SessionState, SessionFlags.
	switch *(*int32)(unsafe.Add(*(*unsafe.Pointer)(unsafe.Pointer(&p)), 16)) {
	case 0:
		return 1
	case 1:
		return 0
	}
	return -1
}

// ---- the PC program ----

var lockScreen elevatedInput

// lockLoop keeps the PC program connected to the copy on the lock screen while there is one.
func lockLoop() {
	sid, last := mySID(), ""
	for ; ; time.Sleep(300 * time.Millisecond) {
		if lockScreen.ready() || sessionLocked(sessionID()) != 1 || !allowed(lockKey, sid) {
			continue
		}
		c, err := dialLock(lockPipe(sessionID()), true)
		if err != nil {
			if !errors.Is(err, os.ErrNotExist) && err.Error() != last {
				last = err.Error()
				log.Println("lock screen:", err)
			}
			continue
		}
		last = ""
		lockScreen.set(c)
		go lockScreen.tillGone(c)
	}
}

// dialLock connects only to a pipe that Windows itself owns, because a password may be typed through it.
func dialLock(pipe string, requireSystem bool) (net.Conn, error) {
	ctx, cancel := context.WithTimeout(context.Background(), time.Second)
	defer cancel()
	c, err := winio.DialPipeAccessImpLevel(ctx, pipe, windows.FILE_READ_DATA|windows.FILE_WRITE_DATA|windows.FILE_READ_ATTRIBUTES|windows.READ_CONTROL|windows.SYNCHRONIZE, winio.PipeImpLevelIdentification)
	if err != nil {
		return nil, err
	}
	if requireSystem {
		if err := ownedBySystem(windows.Handle(c.(interface{ Fd() uintptr }).Fd())); err != nil {
			c.Close()
			return nil, err
		}
	}
	return c, nil
}

func (w *win) LockInput() string {
	if _, err := os.Stat(servicePath()); err != nil {
		return "missing"
	}
	if allowed(lockKey, mySID()) {
		return "on"
	}
	return "off"
}

func (w *win) SetLockInput(on bool) error { return askAdmin(lockKey, "--lock-screen", on) }

// ---- the copy on the lock screen ----

func runLockInput(sid string) error {
	u, err := windows.StringToSid(sid)
	if err != nil {
		return err
	}
	exe, err := os.Executable()
	if err != nil {
		return err
	}
	id := sessionID()
	still := func() bool { return sessionLocked(id) == 1 }
	go func() {
		for still() {
			time.Sleep(100 * time.Millisecond)
		}
		os.Exit(0)
	}()
	return serveLock("O:SYG:SY", lockPipe(id), exe, u.String(), still)
}

// serveLock lets the user write to the pipe, but not open a second one under its name.
func serveLock(owner, pipe, exe, sid string, still func() bool) error {
	l, err := winio.ListenPipe(pipe, &winio.PipeConfig{SecurityDescriptor: owner + "D:P(D;;GA;;;NU)(A;;GA;;;SY)(A;;0x12019b;;;" + sid + ")", InputBufferSize: 64 << 10, OutputBufferSize: 512})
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
				passInput(c, still)
			}
		}()
	}
}

// ---- the service ----

// lockHelper starts that copy when the person at the screen locks the PC, and ends it afterwards.
type lockHelper struct {
	job, process windows.Handle
	session      uint32
	sid          string
	again        time.Time
}

func (h *lockHelper) loop(stop <-chan struct{}, wg *sync.WaitGroup) {
	defer wg.Done()
	for {
		h.step()
		select {
		case <-stop:
			h.end()
			return
		case <-time.After(400 * time.Millisecond):
		}
	}
}

func (h *lockHelper) step() {
	if h.process != 0 {
		if r, _ := windows.WaitForSingleObject(h.process, 0); r == windows.WAIT_OBJECT_0 {
			h.end()
			h.again = time.Now().Add(time.Second)
		}
	}
	id := windows.WTSGetActiveConsoleSessionId()
	if id == 0xFFFFFFFF || sessionLocked(id) != 1 {
		h.end()
		return
	}
	var t windows.Token
	if windows.WTSQueryUserToken(id, &t) != nil { // nobody is signed in
		h.end()
		return
	}
	u, err := t.GetTokenUser()
	t.Close()
	if err != nil || !allowed(lockKey, u.User.Sid.String()) {
		h.end()
		return
	}
	sid := u.User.Sid.String()
	if h.process != 0 && h.session == id && h.sid == sid || time.Now().Before(h.again) {
		return
	}
	h.end()
	if h.job == 0 {
		if h.job, err = killJob(); err != nil {
			log.Println("lock screen:", err)
			h.again = time.Now().Add(time.Minute)
			return
		}
	}
	p, err := onSignInScreen(id, "--lock-input "+sid, h.job)
	if err != nil {
		log.Println("lock screen:", err)
		h.again = time.Now().Add(time.Minute)
		return
	}
	h.process, h.session, h.sid = p, id, sid
}

func (h *lockHelper) end() {
	if h.process != 0 {
		windows.TerminateProcess(h.process, 0)
		windows.CloseHandle(h.process)
		h.process = 0
	}
}

// killJob makes a group of programs that Windows ends together with this one.
func killJob() (windows.Handle, error) {
	j, err := windows.CreateJobObject(nil, nil)
	if err != nil {
		return 0, err
	}
	var i windows.JOBOBJECT_EXTENDED_LIMIT_INFORMATION
	i.BasicLimitInformation.LimitFlags = windows.JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE
	if _, err := windows.SetInformationJobObject(j, windows.JobObjectExtendedLimitInformation, uintptr(unsafe.Pointer(&i)), uint32(unsafe.Sizeof(i))); err != nil {
		windows.CloseHandle(j)
		return 0, err
	}
	return j, nil
}

// onSignInScreen starts a copy of the service where the lock and sign-in screens are.
func onSignInScreen(session uint32, args string, job windows.Handle) (windows.Handle, error) {
	var self, t windows.Token
	if err := windows.OpenProcessToken(windows.CurrentProcess(), windows.TOKEN_DUPLICATE|windows.TOKEN_QUERY, &self); err != nil {
		return 0, err
	}
	defer self.Close()
	if err := windows.DuplicateTokenEx(self, windows.MAXIMUM_ALLOWED, nil, windows.SecurityImpersonation, windows.TokenPrimary, &t); err != nil {
		return 0, err
	}
	defer t.Close()
	if err := windows.SetTokenInformation(t, windows.TokenSessionId, (*byte)(unsafe.Pointer(&session)), 4); err != nil {
		return 0, err
	}
	exe, err := os.Executable()
	if err != nil {
		return 0, err
	}
	app, _ := windows.UTF16PtrFromString(exe)
	cmd, _ := windows.UTF16PtrFromString(`"` + exe + `" ` + args)
	desk, _ := windows.UTF16PtrFromString(`winsta0\Winlogon`)
	si := &windows.StartupInfo{Desktop: desk}
	si.Cb = uint32(unsafe.Sizeof(*si))
	var pi windows.ProcessInformation
	if err := windows.CreateProcessAsUser(t, app, cmd, nil, nil, false, windows.CREATE_NO_WINDOW|windows.CREATE_SUSPENDED, nil, nil, si, &pi); err != nil {
		return 0, err
	}
	defer windows.CloseHandle(pi.Thread)
	if job != 0 {
		if err := windows.AssignProcessToJobObject(job, pi.Process); err != nil {
			windows.TerminateProcess(pi.Process, 1)
			windows.CloseHandle(pi.Process)
			return 0, err
		}
	}
	windows.ResumeThread(pi.Thread)
	return pi.Process, nil
}

// tillGone forgets the link when the other end closes. Nothing is ever written there.
func (e *elevatedInput) tillGone(c net.Conn) {
	io.Copy(io.Discard, c)
	e.mu.Lock()
	if e.c == c {
		e.c = nil
	}
	e.mu.Unlock()
	c.Close()
}
