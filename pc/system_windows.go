package main

import (
	"errors"
	"io/fs"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"syscall"
	"time"
	"unicode"
	"unicode/utf16"
	"unsafe"

	"golang.org/x/sys/windows"
	"golang.org/x/sys/windows/registry"
)

const providerCLSID = "{8C5C7D0E-3B1F-4E57-9A52-6D2F0B7E41C9}"

var (
	credui       = windows.NewLazySystemDLL("credui.dll")
	pPromptCreds = credui.NewProc("CredUIPromptForWindowsCredentialsW")
	pPackAuth    = credui.NewProc("CredPackAuthenticationBufferW")
	pUnpackAuth  = credui.NewProc("CredUnPackAuthenticationBufferW")
	advapi       = windows.NewLazySystemDLL("advapi32.dll")
	pLogonUser   = advapi.NewProc("LogonUserW")
	wtsapi       = windows.NewLazySystemDLL("wtsapi32.dll")
	pWTSQuery    = wtsapi.NewProc("WTSQuerySessionInformationW")
	pSuspend     = windows.NewLazySystemDLL("powrprof.dll").NewProc("SetSuspendState")
	pExecState   = windows.NewLazySystemDLL("kernel32.dll").NewProc("SetThreadExecutionState")
	ole32        = windows.NewLazySystemDLL("ole32.dll")
)

type win struct {
	bt     btState
	atBoot *bootState // set only in the sign-in service
	laser  laserState
	tray   *notifyData
}

func (w *win) Lock() error {
	if r, _, _ := pLockWS.Call(); r == 0 {
		return errors.New("Windows refused to lock the PC.")
	}
	return nil
}

func (w *win) Power(a string) error {
	dir, err := windows.GetSystemDirectory()
	if err != nil {
		return err
	}
	run := func(args ...string) error {
		c := exec.Command(filepath.Join(dir, "shutdown.exe"), args...)
		c.SysProcAttr = &syscall.SysProcAttr{HideWindow: true}
		if err := c.Run(); err != nil {
			return errors.New("Windows refused the request.")
		}
		return nil
	}
	switch a {
	case "sleep":
		go func() { time.Sleep(500 * time.Millisecond); pSuspend.Call(0, 0, 0) }()
		return nil
	case "restart":
		return run("/r", "/t", "10")
	case "shutdown":
		return run("/s", "/t", "10")
	case "cancel":
		return run("/a")
	}
	return errors.New("Unknown power action.")
}

func sessionID() uint32 {
	var id uint32
	windows.ProcessIdToSessionId(windows.GetCurrentProcessId(), &id)
	return id
}

func (w *win) Locked() int {
	if w.atBoot != nil && w.atBoot.nobody() {
		return 1
	}
	var p uintptr
	var n uint32
	r, _, _ := pWTSQuery.Call(0, uintptr(w.session()), 25, uintptr(unsafe.Pointer(&p)), uintptr(unsafe.Pointer(&n)))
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

// Active is false once another user has switched in. A locked screen still counts as active.
func (w *win) Active() bool {
	if w.atBoot != nil {
		return w.atBoot.active()
	}
	var p uintptr
	var n uint32
	r, _, _ := pWTSQuery.Call(0, uintptr(sessionID()), 8, uintptr(unsafe.Pointer(&p)), uintptr(unsafe.Pointer(&n)))
	if r == 0 || p == 0 {
		return true
	}
	defer windows.WTSFreeMemory(p)
	return n < 4 || **(**uint32)(unsafe.Pointer(&p)) == windows.WTSActive
}

func (w *win) UnlockReady() bool {
	k, err := registry.OpenKey(registry.LOCAL_MACHINE, `SOFTWARE\Microsoft\Windows\CurrentVersion\Authentication\Credential Providers\`+providerCLSID, registry.QUERY_VALUE|registry.WOW64_64KEY)
	if err != nil {
		return false
	}
	k.Close()
	return true
}

var entropy = []byte("PhoneRemote v1")

func blob(b []byte) *windows.DataBlob {
	if len(b) == 0 {
		return &windows.DataBlob{}
	}
	return &windows.DataBlob{Size: uint32(len(b)), Data: &b[0]}
}

func dpapi(b []byte, enc bool) ([]byte, error) {
	var out windows.DataBlob
	var err error
	if enc {
		err = windows.CryptProtectData(blob(b), nil, blob(entropy), 0, nil, windows.CRYPTPROTECT_UI_FORBIDDEN, &out)
	} else {
		err = windows.CryptUnprotectData(blob(b), nil, blob(entropy), 0, nil, windows.CRYPTPROTECT_UI_FORBIDDEN, &out)
	}
	if err != nil {
		return nil, err
	}
	defer windows.LocalFree(windows.Handle(unsafe.Pointer(out.Data)))
	return append([]byte{}, unsafe.Slice(out.Data, out.Size)...), nil
}

func (w *win) Protect(b []byte) ([]byte, error)   { return dpapi(b, true) }
func (w *win) Unprotect(b []byte) ([]byte, error) { return dpapi(b, false) }

func currentUser() (string, error) {
	b := make([]uint16, 512)
	n := uint32(len(b))
	if err := windows.GetUserNameEx(windows.NameSamCompatible, &b[0], &n); err != nil {
		return "", err
	}
	return windows.UTF16ToString(b), nil
}

type creduiInfo struct {
	size          uint32
	parent        uintptr
	message, capt *uint16
	banner        uintptr
}

// AskPassword uses the standard Windows password window, so the password never passes
// through the settings page, and checks the password before anything is saved.
func (w *win) AskPassword() (string, []byte, error) {
	user, err := currentUser()
	if err != nil {
		return "", nil, err
	}
	u, _ := windows.UTF16PtrFromString(user)
	empty, _ := windows.UTF16PtrFromString("")
	in := make([]byte, 1024)
	inLen := uint32(len(in))
	if r, _, e := pPackAuth.Call(1, uintptr(unsafe.Pointer(u)), uintptr(unsafe.Pointer(empty)), uintptr(unsafe.Pointer(&in[0])), uintptr(unsafe.Pointer(&inLen))); r == 0 {
		return "", nil, e
	}
	capt, _ := windows.UTF16PtrFromString("Phone Remote: set up fingerprint unlock")
	text := "Type the Windows password for " + user + ". Use the account password, not the PIN."
	for try := 0; try < 3; try++ {
		m, _ := windows.UTF16PtrFromString(text)
		ci := creduiInfo{message: m, capt: capt}
		ci.size = uint32(unsafe.Sizeof(ci))
		var pkg, outLen, save uint32
		var out uintptr
		r, _, _ := pPromptCreds.Call(uintptr(unsafe.Pointer(&ci)), 0, uintptr(unsafe.Pointer(&pkg)), uintptr(unsafe.Pointer(&in[0])), uintptr(inLen),
			uintptr(unsafe.Pointer(&out)), uintptr(unsafe.Pointer(&outLen)), uintptr(unsafe.Pointer(&save)), 1)
		if r != 0 {
			return "", nil, errors.New("Setup was cancelled.")
		}
		un, dn, pn := make([]uint16, 514), make([]uint16, 338), make([]uint16, 257)
		ul, dl, pl := uint32(len(un)), uint32(len(dn)), uint32(len(pn))
		r, _, e := pUnpackAuth.Call(1, out, uintptr(outLen), uintptr(unsafe.Pointer(&un[0])), uintptr(unsafe.Pointer(&ul)),
			uintptr(unsafe.Pointer(&dn[0])), uintptr(unsafe.Pointer(&dl)), uintptr(unsafe.Pointer(&pn[0])), uintptr(unsafe.Pointer(&pl)))
		wipe(unsafe.Slice(*(**byte)(unsafe.Pointer(&out)), outLen))
		windows.CoTaskMemFree(*(*unsafe.Pointer)(unsafe.Pointer(&out)))
		if r == 0 {
			return "", nil, e
		}
		pw := pn[:0]
		for _, c := range pn {
			if c == 0 {
				break
			}
			pw = append(pw, c)
		}
		if len(pw) == 0 {
			return "", nil, errors.New("This Windows account needs a password for fingerprint unlock. Set one in Windows Settings, Accounts, Sign-in options.")
		}
		err := checkPassword(user, pn)
		if err == nil {
			p := []byte(string(utf16.Decode(pw)))
			for i := range pn {
				pn[i] = 0
			}
			return user, p, nil
		}
		for i := range pn {
			pn[i] = 0
		}
		if err != windows.ERROR_LOGON_FAILURE {
			return "", nil, errors.New("Windows did not accept this account: " + err.Error())
		}
		text = "That password was not correct. Type the Windows password for " + user + ". Use the account password, not the PIN."
	}
	return "", nil, errors.New("The password was not correct. Nothing was saved.")
}

func checkPassword(user string, pw []uint16) error {
	dom, name, ok := strings.Cut(user, `\`)
	if !ok {
		dom, name = ".", user
	}
	d, _ := windows.UTF16PtrFromString(dom)
	n, _ := windows.UTF16PtrFromString(name)
	for _, typ := range []uintptr{2, 3} { // interactive, then network where policy forbids the first
		var t windows.Token
		r, _, e := pLogonUser.Call(uintptr(unsafe.Pointer(n)), uintptr(unsafe.Pointer(d)), uintptr(unsafe.Pointer(&pw[0])), typ, 0, uintptr(unsafe.Pointer(&t)))
		if r != 0 {
			t.Close()
			return nil
		}
		if e != windows.ERROR_LOGON_TYPE_NOT_GRANTED {
			return e
		}
	}
	return windows.ERROR_LOGON_TYPE_NOT_GRANTED
}

const pipeMagic = 0x31524850 // "PHR1"

func pipeName(session uint32) string { return `\\.\pipe\PhoneRemoteUnlock-` + itoa(int(session)) }

// session is the one whose sign-in screen and lock state matter.
func (w *win) session() uint32 {
	if w.atBoot != nil {
		return windows.WTSGetActiveConsoleSessionId()
	}
	return sessionID()
}

// sendToSignIn gives the credentials to our part of the sign-in screen, after checking that
// the listener really belongs to Windows itself and is not another program using the name.
func sendToSignIn(name, user string, password []byte, requireSystem bool) error {
	p, _ := windows.UTF16PtrFromString(name)
	// Explicit rights: the pipe refuses the "create another instance" right in GENERIC_WRITE.
	h, err := windows.CreateFile(p, windows.FILE_READ_DATA|windows.FILE_WRITE_DATA|windows.FILE_READ_ATTRIBUTES|windows.READ_CONTROL|windows.SYNCHRONIZE,
		0, nil, windows.OPEN_EXISTING, windows.SECURITY_SQOS_PRESENT|windows.SECURITY_IDENTIFICATION, 0)
	if err != nil {
		return err
	}
	defer windows.CloseHandle(h)
	if requireSystem {
		if err := ownedBySystem(h); err != nil {
			return err
		}
	}
	u, pw := utf16.Encode([]rune(user)), utf16.Encode([]rune(string(password)))
	b := make([]byte, 0, 8+2*len(u)+2*len(pw))
	put := func(v uint16) { b = append(b, byte(v), byte(v>>8)) }
	put(pipeMagic & 0xFFFF)
	put(pipeMagic >> 16)
	put(uint16(len(u)))
	put(uint16(len(pw)))
	for _, c := range append(u, pw...) {
		put(c)
	}
	defer wipe(b)
	var n uint32
	if err := windows.WriteFile(h, b, &n, nil); err != nil {
		return err
	}
	var ack [1]byte
	if err := windows.ReadFile(h, ack[:], &n, nil); err != nil {
		return err
	}
	if n != 1 || ack[0] != 1 {
		return errors.New("The sign-in screen refused the request.")
	}
	return nil
}

func ownedBySystem(h windows.Handle) error {
	sd, err := windows.GetSecurityInfo(h, windows.SE_KERNEL_OBJECT, windows.OWNER_SECURITY_INFORMATION)
	if err != nil {
		return err
	}
	o, _, err := sd.Owner()
	if err != nil || o == nil || !o.IsWellKnown(windows.WinLocalSystemSid) {
		return errNotSystem
	}
	return nil
}

var errNotSystem = errors.New("Another program is using the unlock channel, so nothing was sent. Restart the PC.")

func (w *win) Unlock(user string, password []byte, onWait func()) error {
	if !w.UnlockReady() {
		return errors.New("The sign-in screen part is not installed on the PC.")
	}
	pExecState.Call(2 | 1) // wake the display and keep the PC awake
	sent := false
	for i := 0; i < 80 && !sent; i++ {
		err := sendToSignIn(pipeName(w.session()), user, password, true)
		if err == nil {
			sent = true
			break
		}
		if err != windows.ERROR_FILE_NOT_FOUND && err != windows.ERROR_PIPE_BUSY && err != windows.ERROR_BROKEN_PIPE {
			return err
		}
		if i == 4 && w.atBoot != nil {
			wakeSignIn(w.session())
		}
		if i == 12 {
			onWait()
		}
		time.Sleep(250 * time.Millisecond)
	}
	if !sent {
		return errors.New("The sign-in screen did not answer. Press any key on the PC and try again.")
	}
	tries := 48
	if w.atBoot != nil {
		tries = 120 // the first sign-in takes longer than an unlock
	}
	for i := 0; i < tries; i++ {
		if w.Locked() == 0 {
			return nil
		}
		time.Sleep(250 * time.Millisecond)
	}
	return errors.New("Windows did not accept the saved password. If you changed it, set up unlock again on the PC.")
}

func plain(s string) string {
	return strings.Join(strings.FieldsFunc(strings.ToLower(s), func(r rune) bool { return !unicode.IsLetter(r) && !unicode.IsNumber(r) && !unicode.IsMark(r) }), " ")
}

// Things without a Start menu shortcut file. Nothing else can be started from the phone.
var builtin = map[string]string{
	"settings": "ms-settings:", "calculator": "calc.exe", "notepad": "notepad.exe", "paint": "mspaint.exe",
	"file explorer": "explorer.exe", "explorer": "explorer.exe", "files": "explorer.exe", "my computer": "explorer.exe",
	"task manager": "taskmgr.exe", "control panel": "control.exe", "store": "ms-windows-store:", "photos": "ms-photos:",
	"camera": "microsoft.windows.camera:", "browser": "https://www.google.com", "clock": "ms-clock:", "snipping tool": "ms-screenclip:",
	"command prompt": "cmd.exe",
}

func bestApp(q string, names map[string]string) (string, bool) {
	best, score := "", 0
	for n := range names {
		s := 0
		pn := plain(n)
		switch {
		case pn == q:
			s = 1000
		case strings.HasPrefix(pn, q+" "):
			s = 700
		case strings.Contains(" "+pn+" ", " "+q+" "):
			s = 500
		case strings.ReplaceAll(pn, " ", "") == strings.ReplaceAll(q, " ", ""):
			s = 900
		case strings.HasPrefix(pn, q) && len(q) >= 3:
			s = 300
		}
		if s == 0 {
			continue
		}
		s -= len(pn)
		if s > score || s == score && n < best {
			best, score = n, s
		}
	}
	return best, best != ""
}

func (w *win) Open(q string) (string, error) {
	q = plain(q)
	if q == "" {
		return "", errors.New("Say the name of the app to open.")
	}
	names := map[string]string{}
	for k, v := range builtin {
		names[k] = v
	}
	for _, id := range []*windows.KNOWNFOLDERID{windows.FOLDERID_CommonPrograms, windows.FOLDERID_Programs} {
		root, err := windows.KnownFolderPath(id, 0)
		if err != nil {
			continue
		}
		filepath.WalkDir(root, func(p string, d fs.DirEntry, err error) error {
			if err == nil && !d.IsDir() && strings.EqualFold(filepath.Ext(p), ".lnk") {
				n := strings.TrimSuffix(d.Name(), filepath.Ext(p))
				if !strings.Contains(strings.ToLower(n), "uninstall") {
					names[n] = p
				}
			}
			return nil
		})
	}
	n, ok := bestApp(q, names)
	if !ok {
		return "", errors.New("No app called \"" + q + "\" in the Start menu.")
	}
	return n, shellOpen(names[n], "")
}

// RunSetup installs quietly, the way it is installed now. Setup asks for administrator rights itself.
func (w *win) RunSetup(path string) error {
	unlock := "0"
	if w.UnlockReady() {
		unlock = "1"
	}
	return shellOpen(path, "/S /RELAUNCH /UNLOCK="+unlock)
}

// openLocked lets others read the file but not change, replace or delete it.
func openLocked(p string) (*os.File, error) {
	n, err := windows.UTF16PtrFromString(p)
	if err != nil {
		return nil, err
	}
	h, err := windows.CreateFile(n, windows.GENERIC_READ, windows.FILE_SHARE_READ, nil, windows.OPEN_EXISTING, 0, 0)
	if err != nil {
		return nil, err
	}
	return os.NewFile(uintptr(h), p), nil
}

func (w *win) Launch(t string) error {
	if !strings.Contains(t[:min(len(t), 8)], "://") {
		if _, err := os.Stat(t); err != nil {
			return errors.New("Not found on the PC: " + t)
		}
	}
	return shellOpen(t, "")
}

func shellOpen(target, args string) error {
	v, _ := windows.UTF16PtrFromString("open")
	t, err := windows.UTF16PtrFromString(target)
	if err != nil {
		return err
	}
	var a *uint16
	if args != "" {
		a, _ = windows.UTF16PtrFromString(args)
	}
	return windows.ShellExecute(0, v, t, a, nil, windows.SW_SHOWNORMAL)
}

func dataDir() string {
	d, err := windows.KnownFolderPath(windows.FOLDERID_LocalAppData, 0)
	if err != nil {
		d = os.Getenv("LOCALAPPDATA")
	}
	return filepath.Join(d, "PhoneRemote")
}
