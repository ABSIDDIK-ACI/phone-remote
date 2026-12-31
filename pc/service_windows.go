package main

import (
	"context"
	"encoding/binary"
	"encoding/json"
	"errors"
	"io"
	"log"
	"net"
	"os"
	"path/filepath"
	"runtime"
	"sync"
	"time"
	"unsafe"

	winio "github.com/Microsoft/go-winio"
	"golang.org/x/sys/windows"
	"golang.org/x/sys/windows/registry"
	"golang.org/x/sys/windows/svc"
)

const (
	serviceName = "PhoneRemoteSignIn"
	sharePipe   = `\\.\pipe\PhoneRemoteSignIn`
	signinKey   = `SOFTWARE\PhoneRemote\SignIn` // only administrators can write here; values are sealed for the service
)

// bootState answers whether the sign-in screen is up with nobody signed in.
type bootState struct {
	mu      sync.Mutex
	since   time.Time   // when somebody was first seen signed in
	phones  func() bool // no phone can sign in: do not listen at all
	restart time.Time   // no listening until then, so that everything opens afresh after sleep
}

func consoleUser() (string, bool) {
	id := windows.WTSGetActiveConsoleSessionId()
	if id == 0xFFFFFFFF {
		return "", false
	}
	var p uintptr
	var n uint32
	r, _, _ := pWTSQuery.Call(0, uintptr(id), 5, uintptr(unsafe.Pointer(&p)), uintptr(unsafe.Pointer(&n)))
	if r == 0 || p == 0 {
		return "", false
	}
	defer windows.WTSFreeMemory(p)
	return windows.UTF16PtrToString(*(**uint16)(unsafe.Pointer(&p))), true
}

func (b *bootState) nobody() bool {
	u, ok := consoleUser()
	return ok && u == ""
}

// active stays true for a moment after the sign-in, so that the phone still gets the answer.
func (b *bootState) active() bool {
	if b.phones != nil && !b.phones() {
		return false
	}
	u, ok := consoleUser()
	b.mu.Lock()
	defer b.mu.Unlock()
	if !ok || time.Now().Before(b.restart) {
		return false
	}
	if u == "" {
		b.since = time.Time{}
		return true
	}
	if b.since.IsZero() {
		b.since = time.Now()
	}
	return !b.first(time.Now())
}

func (b *bootState) first(now time.Time) bool { return now.Sub(b.since) > 3*time.Second }

func (b *bootState) refresh() {
	b.mu.Lock()
	b.restart = time.Now().Add(3 * time.Second)
	b.mu.Unlock()
}

// bootWin is the PC as seen from the sign-in screen: it can be unlocked or switched off, nothing else.
type bootWin struct{ *win }

var errNobody = errors.New("Sign in first.")

func (bootWin) Move(x, y int)                        {}
func (bootWin) Button(b string, down bool)           {}
func (bootWin) Scroll(x, y int)                      {}
func (bootWin) Laser(on bool)                        {}
func (bootWin) Text(s string)                        {}
func (bootWin) Key(k string, m []string) error       { return errNobody }
func (bootWin) Open(q string) (string, error)        { return "", errNobody }
func (bootWin) Launch(string) error                  { return errNobody }
func (bootWin) RunSetup(string) error                { return errNobody }
func (bootWin) Lock() error                          { return errNobody }
func (bootWin) AskPassword() (string, []byte, error) { return "", nil, errNobody }
func (bootWin) Discoverable(time.Duration)           {}
func (bootWin) Hold(string, bool)                    {}
func (bootWin) PadDriver() bool                      { return false }
func (bootWin) AdminWindows() string                 { return "missing" }
func (bootWin) SetAdminWindows(bool) error           { return errNobody }

type signinService struct{}

func runService() {
	exe, err := os.Executable()
	if err == nil { // this folder can be written only by administrators and the service
		lp := filepath.Join(filepath.Dir(exe), "service.log")
		if st, err := os.Stat(lp); err == nil && st.Size() > 1<<20 {
			os.Rename(lp, lp+".old")
		}
		if f, err := os.OpenFile(lp, os.O_CREATE|os.O_APPEND|os.O_WRONLY, 0600); err == nil {
			log.SetOutput(f)
		}
	}
	if err := svc.Run(serviceName, signinService{}); err != nil {
		log.Println("service:", err)
	}
}

func (signinService) Execute(_ []string, req <-chan svc.ChangeRequest, st chan<- svc.Status) (bool, uint32) {
	const accepts = svc.AcceptStop | svc.AcceptShutdown | svc.AcceptPowerEvent
	st <- svc.Status{State: svc.StartPending}
	log.Println("sign-in service", version, "started")
	b := &bootState{}
	if u, _ := consoleUser(); u != "" {
		b.since = time.Now().Add(-time.Minute) // started while somebody is signed in: stay out of the way
	}
	w := &win{atBoot: b}
	name, _ := os.Hostname()
	s := newSignInServer(bootWin{w}, portNumber(), name)
	loadOwners(s)
	b.phones = func() bool {
		s.mu.Lock()
		defer s.mu.Unlock()
		return len(s.cfg.Devices) > 0
	}
	go sharePipeLoop(s)
	go s.listen()
	go w.listenBluetooth(s.serve)
	stop, ended := make(chan struct{}), make(chan struct{})
	go func() {
		(&inputHelpers{}).loop(stop)
		close(ended)
	}()
	st <- svc.Status{State: svc.Running, Accepts: accepts}
	for r := range req {
		switch r.Cmd {
		case svc.Interrogate:
			st <- r.CurrentStatus
		case svc.PowerEvent:
			if r.EventType == 0x12 || r.EventType == 0x7 { // back from sleep or fast startup
				b.refresh()
			}
		case svc.Stop, svc.Shutdown:
			st <- svc.Status{State: svc.StopPending}
			close(stop)
			select {
			case <-ended:
			case <-time.After(5 * time.Second):
			}
			log.Println("sign-in service stopped")
			return false, 0
		}
	}
	return false, 0
}

func loadOwners(s *server) {
	k, err := registry.OpenKey(registry.LOCAL_MACHINE, signinKey, registry.QUERY_VALUE|registry.WOW64_64KEY)
	if err != nil {
		return
	}
	defer k.Close()
	names, _ := k.ReadValueNames(0)
	for _, sid := range names {
		b, _, err := k.GetBinaryValue(sid)
		if err == nil {
			b, err = dpapi(b, false)
		}
		var r signinRecord
		if err == nil {
			err = json.Unmarshal(b, &r)
			wipe(b)
		}
		if err == nil {
			_, err = s.setOwner(sid, r)
		}
		if err != nil {
			log.Println("saved phones:", err)
		}
	}
}

func storeOwner(sid string, r signinRecord) error {
	k, _, err := registry.CreateKey(registry.LOCAL_MACHINE, signinKey, registry.SET_VALUE|registry.WOW64_64KEY)
	if err != nil {
		return err
	}
	defer k.Close()
	if len(r.Devices) == 0 {
		if err := k.DeleteValue(sid); err != nil && err != registry.ErrNotExist {
			return err
		}
		return nil
	}
	b, err := json.Marshal(r)
	if err != nil {
		return err
	}
	defer wipe(b)
	sealed, err := dpapi(b, true)
	if err != nil {
		return err
	}
	return k.SetBinaryValue(sid, sealed)
}

func sendJSON(w io.Writer, v any) error {
	b, err := json.Marshal(v)
	if err != nil {
		return err
	}
	defer wipe(b)
	_, err = w.Write(append(binary.BigEndian.AppendUint32(nil, uint32(len(b))), b...))
	return err
}

func recvJSON(r io.Reader, v any) error {
	var h [4]byte
	if _, err := io.ReadFull(r, h[:]); err != nil {
		return err
	}
	n := binary.BigEndian.Uint32(h[:])
	if n > 256<<10 {
		return errors.New("too long")
	}
	b := make([]byte, n)
	defer wipe(b)
	if _, err := io.ReadFull(r, b); err != nil {
		return err
	}
	return json.Unmarshal(b, v)
}

// sharePipeLoop takes registrations from the PC programs of signed-in users. Network logons are refused.
func sharePipeLoop(s *server) {
	for ; ; time.Sleep(5 * time.Second) {
		l, err := winio.ListenPipe(sharePipe, &winio.PipeConfig{SecurityDescriptor: "O:SYG:SYD:(D;;GA;;;NU)(A;;GA;;;SY)(A;;0x12019b;;;IU)", InputBufferSize: 8192, OutputBufferSize: 8192})
		if err != nil {
			log.Println("registration channel:", err)
			continue
		}
		for {
			c, err := l.Accept()
			if err != nil {
				log.Println("registration channel:", err)
				break
			}
			go func() {
				defer c.Close()
				c.SetDeadline(time.Now().Add(5 * time.Second))
				if err := register(s, c); err != nil {
					log.Println("registration:", err)
				}
			}()
		}
		l.Close()
	}
}

var registerMu sync.Mutex

func register(s *server, c net.Conn) error {
	var r signinRecord
	if err := recvJSON(c, &r); err != nil { // Windows wants data read before it names the caller
		return err
	}
	sid, err := callerSID(c)
	if err != nil {
		return err
	}
	registerMu.Lock()
	defer registerMu.Unlock()
	out, err := s.setOwner(sid, r)
	if err == nil {
		err = storeOwner(sid, r)
	}
	if err != nil {
		return err
	}
	return sendJSON(c, out)
}

// callerSID is the Windows user at the other end, as Windows itself reports it.
func callerSID(c net.Conn) (string, error) {
	f, ok := c.(interface{ Fd() uintptr })
	if !ok {
		return "", errors.New("no pipe")
	}
	runtime.LockOSThread()
	if r, _, e := advapi.NewProc("ImpersonateNamedPipeClient").Call(f.Fd()); r == 0 {
		runtime.UnlockOSThread()
		return "", e
	}
	var t windows.Token
	err := windows.OpenThreadToken(windows.CurrentThread(), windows.TOKEN_QUERY, true, &t)
	if e := windows.RevertToSelf(); e != nil {
		return "", e // the thread stays locked to this goroutine and ends with it
	}
	runtime.UnlockOSThread()
	if err != nil {
		return "", err
	}
	defer t.Close()
	u, err := t.GetTokenUser()
	if err != nil {
		return "", err
	}
	return u.User.Sid.String(), nil
}

// shareWithService keeps the service up to date, and collects the pass left by a sign-in from the phone.
func (w *win) shareWithService(s *server) {
	wake := make(chan struct{}, 1)
	s.mu.Lock()
	s.changed = func() {
		select {
		case wake <- struct{}{}:
		default:
		}
	}
	s.mu.Unlock()
	start := time.Now()
	for {
		state := ""
		err := shareOnce(s, true)
		switch {
		case err == nil:
			state = "on"
			if len(s.signinRecord().Devices) == 0 {
				state = "ready, set up unlock for a phone"
			}
		case !errors.Is(err, os.ErrNotExist) && !errors.Is(err, windows.ERROR_FILE_NOT_FOUND):
			state = "not answering"
			log.Println("sign-in service:", err)
		}
		s.mu.Lock()
		s.signin = state
		s.mu.Unlock()
		wait := time.Minute
		if time.Since(start) < time.Minute {
			wait = 3 * time.Second
		}
		select {
		case <-wake:
			time.Sleep(300 * time.Millisecond)
		case <-time.After(wait):
		}
	}
}

func shareOnce(s *server, requireSystem bool) error {
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	c, err := winio.DialPipeAccessImpLevel(ctx, sharePipe, windows.FILE_READ_DATA|windows.FILE_WRITE_DATA|windows.FILE_READ_ATTRIBUTES|windows.READ_CONTROL|windows.SYNCHRONIZE, winio.PipeImpLevelIdentification)
	if err != nil {
		return err
	}
	defer c.Close()
	c.SetDeadline(time.Now().Add(5 * time.Second))
	if requireSystem {
		if err := ownedBySystem(windows.Handle(c.(interface{ Fd() uintptr }).Fd())); err != nil {
			return err
		}
	}
	if err := sendJSON(c, s.signinRecord()); err != nil {
		return err
	}
	var r signinReply
	if err := recvJSON(c, &r); err != nil {
		return err
	}
	s.takeQuick(r)
	return nil
}

// wakeSignIn presses one key on the sign-in screen, which lifts the clock picture so that
// Windows asks for a sign-in. A service cannot press keys there itself, so a copy of it does.
func wakeSignIn(session uint32) {
	err := func() error {
		var self, t windows.Token
		if err := windows.OpenProcessToken(windows.CurrentProcess(), windows.TOKEN_DUPLICATE|windows.TOKEN_QUERY, &self); err != nil {
			return err
		}
		defer self.Close()
		if err := windows.DuplicateTokenEx(self, windows.MAXIMUM_ALLOWED, nil, windows.SecurityImpersonation, windows.TokenPrimary, &t); err != nil {
			return err
		}
		defer t.Close()
		if err := windows.SetTokenInformation(t, windows.TokenSessionId, (*byte)(unsafe.Pointer(&session)), 4); err != nil {
			return err
		}
		exe, err := os.Executable()
		if err != nil {
			return err
		}
		app, _ := windows.UTF16PtrFromString(exe)
		cmd, _ := windows.UTF16PtrFromString(`"` + exe + `" --wake`)
		desk, _ := windows.UTF16PtrFromString(`winsta0\Winlogon`)
		si := &windows.StartupInfo{Desktop: desk}
		si.Cb = uint32(unsafe.Sizeof(*si))
		var pi windows.ProcessInformation
		if err := windows.CreateProcessAsUser(t, app, cmd, nil, nil, false, windows.CREATE_NO_WINDOW, nil, nil, si, &pi); err != nil {
			return err
		}
		windows.CloseHandle(pi.Thread)
		windows.CloseHandle(pi.Process)
		return nil
	}()
	if err != nil {
		log.Println("wake sign-in screen:", err)
	}
}
