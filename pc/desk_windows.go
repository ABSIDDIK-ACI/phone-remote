package main

import (
	"encoding/json"
	"errors"
	"io"
	"log"
	"math"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"strings"
	"sync"
	"syscall"
	"time"
	"unsafe"

	"golang.org/x/sys/windows"
)

var (
	combase       = windows.NewLazySystemDLL("combase.dll")
	dwmapi        = windows.NewLazySystemDLL("dwmapi.dll")
	pCoInit       = ole32.NewProc("CoInitializeEx")
	pCoUninit     = ole32.NewProc("CoUninitialize")
	pCoCreate     = ole32.NewProc("CoCreateInstance")
	pRoFactory    = combase.NewProc("RoGetActivationFactory")
	pStrCreate    = combase.NewProc("WindowsCreateString")
	pStrDelete    = combase.NewProc("WindowsDeleteString")
	pStrBuffer    = combase.NewProc("WindowsGetStringRawBuffer")
	pOpenClip     = user32.NewProc("OpenClipboard")
	pCloseClip    = user32.NewProc("CloseClipboard")
	pEmptyClip    = user32.NewProc("EmptyClipboard")
	pGetClip      = user32.NewProc("GetClipboardData")
	pSetClip      = user32.NewProc("SetClipboardData")
	pGlobalAlloc  = kernel32.NewProc("GlobalAlloc")
	pGlobalFree   = kernel32.NewProc("GlobalFree")
	pGlobalLock   = kernel32.NewProc("GlobalLock")
	pGlobalUnlock = kernel32.NewProc("GlobalUnlock")
	pGlobalSize   = kernel32.NewProc("GlobalSize")
	pPowerStatus  = kernel32.NewProc("GetSystemPowerStatus")
	pEnumWindows  = user32.NewProc("EnumWindows")
	pIsVisible    = user32.NewProc("IsWindowVisible")
	pIsIconic     = user32.NewProc("IsIconic")
	pGetWindow    = user32.NewProc("GetWindow")
	pGetLong      = user32.NewProc("GetWindowLongW")
	pGetText      = user32.NewProc("GetWindowTextW")
	pWindowPID    = user32.NewProc("GetWindowThreadProcessId")
	pForeground   = user32.NewProc("GetForegroundWindow")
	pDwmAttr      = dwmapi.NewProc("DwmGetWindowAttribute")
	pLookupBegin  = ws2.NewProc("WSALookupServiceBeginW")
	pLookupEnd    = ws2.NewProc("WSALookupServiceEnd")
	pFindRadio    = bthprops.NewProc("BluetoothFindFirstRadio")
	pFindRadioEnd = bthprops.NewProc("BluetoothFindRadioClose")
)

// at reads memory that Windows owns.
func at(p uintptr) unsafe.Pointer { return *(*unsafe.Pointer)(unsafe.Pointer(&p)) }

// ---- clipboard ----

func openClip() error {
	for i := 0; i < 20; i++ { // another program may be using it
		if r, _, _ := pOpenClip.Call(0); r != 0 {
			return nil
		}
		time.Sleep(25 * time.Millisecond)
	}
	return errors.New("The PC's clipboard is busy. Try again.")
}

func (w *win) ClipGet() (string, error) {
	runtime.LockOSThread()
	defer runtime.UnlockOSThread()
	if err := openClip(); err != nil {
		return "", err
	}
	defer pCloseClip.Call()
	h, _, _ := pGetClip.Call(13) // CF_UNICODETEXT
	if h == 0 {
		return "", nil
	}
	n, _, _ := pGlobalSize.Call(h)
	if n > 1<<20 {
		return "", errClipBig
	}
	p, _, _ := pGlobalLock.Call(h)
	if p == 0 {
		return "", nil
	}
	defer pGlobalUnlock.Call(h)
	return strings.ReplaceAll(windows.UTF16ToString(unsafe.Slice((*uint16)(at(p)), n/2)), "\r\n", "\n"), nil
}

func (w *win) ClipSet(s string) error {
	runtime.LockOSThread()
	defer runtime.UnlockOSThread()
	s = strings.ReplaceAll(strings.ReplaceAll(s, "\r\n", "\n"), "\n", "\r\n")
	b, err := windows.UTF16FromString(strings.ReplaceAll(s, "\x00", ""))
	if err != nil {
		return err
	}
	bad := errors.New("Windows did not accept the text.")
	h, _, _ := pGlobalAlloc.Call(2, uintptr(len(b)*2))
	if h == 0 {
		return bad
	}
	p, _, _ := pGlobalLock.Call(h)
	copy(unsafe.Slice((*uint16)(at(p)), len(b)), b)
	pGlobalUnlock.Call(h)
	// The clipboard needs an owner window, or the text is refused.
	own := uintptr(0)
	if w.tray != nil {
		own = w.tray.hwnd
	}
	for i := 0; ; i++ {
		if r, _, _ := pOpenClip.Call(own); r != 0 {
			break
		}
		if i == 20 {
			pGlobalFree.Call(h)
			return errors.New("The PC's clipboard is busy. Try again.")
		}
		time.Sleep(25 * time.Millisecond)
	}
	defer pCloseClip.Call()
	pEmptyClip.Call()
	if r, _, _ := pSetClip.Call(13, h); r == 0 {
		pGlobalFree.Call(h)
		return bad
	}
	return nil
}

// ---- COM ----

func com(o uintptr, n int, a ...uintptr) int32 {
	vt := *(*uintptr)(at(o))
	f := *(*uintptr)(at(vt + uintptr(n)*unsafe.Sizeof(vt)))
	r, _, _ := syscall.SyscallN(f, append([]uintptr{o}, a...)...)
	return int32(r)
}

func unref(o uintptr) {
	if o != 0 {
		com(o, 2)
	}
}

// ptr gives Windows the address of a variable. The variable is kept off the stack, which Go may move.
func ptr[T any](p *T) uintptr {
	stay(unsafe.Pointer(p))
	return uintptr(unsafe.Pointer(p))
}

var (
	stayOn bool
	stayAt unsafe.Pointer
)

//go:noinline
func stay(p unsafe.Pointer) {
	if stayOn {
		stayAt = p
	}
}

var (
	clsEnumerator = windows.GUID{Data1: 0xBCDE0395, Data2: 0xE52F, Data3: 0x467C, Data4: [8]byte{0x8E, 0x3D, 0xC4, 0x57, 0x92, 0x91, 0x69, 0x2E}}
	iidEnumerator = windows.GUID{Data1: 0xA95664D2, Data2: 0x9614, Data3: 0x4F35, Data4: [8]byte{0xA7, 0x46, 0xDE, 0x8D, 0xB6, 0x36, 0x17, 0xE6}}
	iidVolume     = windows.GUID{Data1: 0x5CDF2C82, Data2: 0x841E, Data3: 0x4546, Data4: [8]byte{0x97, 0x22, 0x0C, 0xF7, 0x40, 0x78, 0x22, 0x9A}}
)

// speaker runs f with the volume control of the speakers Windows uses now.
func speaker(f func(v uintptr) int32) error {
	runtime.LockOSThread()
	defer runtime.UnlockOSThread()
	none := errors.New("This PC has no sound output now.")
	if r, _, _ := pCoInit.Call(0, 0); int32(r) >= 0 {
		defer pCoUninit.Call()
	}
	var en, dev, vol uintptr
	if r, _, _ := pCoCreate.Call(ptr(&clsEnumerator), 0, 23, ptr(&iidEnumerator), ptr(&en)); int32(r) < 0 || en == 0 {
		return none
	}
	defer unref(en)
	if com(en, 4, 0, 1, ptr(&dev)) < 0 || dev == 0 { // GetDefaultAudioEndpoint, playback, multimedia
		return none
	}
	defer unref(dev)
	if com(dev, 3, ptr(&iidVolume), 23, 0, ptr(&vol)) < 0 || vol == 0 { // Activate
		return none
	}
	defer unref(vol)
	if f(vol) < 0 {
		return errors.New("Windows did not change the volume.")
	}
	return nil
}

func (w *win) Volume() (int, bool, error) {
	var v float32
	var q int32
	err := speaker(func(o uintptr) int32 {
		if r := com(o, 9, ptr(&v)); r < 0 { // GetMasterVolumeLevelScalar
			return r
		}
		return com(o, 15, ptr(&q)) // GetMute
	})
	return int(math.Round(float64(v) * 100)), q != 0, err
}

func (w *win) SetVolume(n int) error {
	return speaker(func(o uintptr) int32 {
		if n > 0 {
			com(o, 14, 0, 0) // moving the slider ends mute, as in Windows
		}
		return com(o, 7, uintptr(math.Float32bits(float32(n)/100)), 0)
	})
}

func (w *win) SetMute(on bool) error {
	v := uintptr(0)
	if on {
		v = 1
	}
	return speaker(func(o uintptr) int32 { return com(o, 14, v, 0) })
}

func (w *win) Battery() (int, bool) {
	var s struct {
		ac, flag, pct, save byte
		left, full          uint32
	}
	if r, _, _ := pPowerStatus.Call(ptr(&s)); r == 0 || s.flag == 255 || s.flag&128 != 0 || s.pct > 100 {
		return -1, false
	}
	return int(s.pct), s.ac == 1
}

// ---- windows ----

var (
	enumMu   sync.Mutex
	enumList []uintptr
	enumProc = sync.OnceValue(func() uintptr {
		return windows.NewCallback(func(h, _ uintptr) uintptr { enumList = append(enumList, h); return 1 })
	})
)

func winPID(h uintptr) uint32 {
	var pid uint32
	pWindowPID.Call(h, ptr(&pid))
	return pid
}

func appName(pid uint32) string {
	p, err := windows.OpenProcess(windows.PROCESS_QUERY_LIMITED_INFORMATION, false, pid)
	if err != nil {
		return ""
	}
	defer windows.CloseHandle(p)
	b := make([]uint16, 1024)
	n := uint32(len(b))
	if windows.QueryFullProcessImageName(p, 0, &b[0], &n) != nil {
		return ""
	}
	x := filepath.Base(windows.UTF16ToString(b[:n]))
	return strings.TrimSuffix(strings.TrimSuffix(x, ".exe"), ".EXE")
}

// Windows lists what Alt+Tab would show.
func (w *win) Windows() []window {
	enumMu.Lock()
	enumList = nil
	pEnumWindows.Call(enumProc(), 0)
	l := enumList
	enumMu.Unlock()
	var out []window
	for _, h := range l {
		if v, _, _ := pIsVisible.Call(h); v == 0 {
			continue
		}
		if o, _, _ := pGetWindow.Call(h, 4); o != 0 { // belongs to another window
			continue
		}
		if x, _, _ := pGetLong.Call(h, uintptr(0xFFFFFFEC)); x&0x80 != 0 { // a tool window
			continue
		}
		cloaked := uint32(0) // on another desktop, or a Store app that sleeps
		if pDwmAttr.Find() == nil {
			pDwmAttr.Call(h, 14, ptr(&cloaked), 4)
		}
		var t [256]uint16
		pGetText.Call(h, ptr(&t[0]), 256)
		name := windows.UTF16ToString(t[:])
		if cloaked != 0 || name == "" || name == "Program Manager" {
			continue
		}
		small, _, _ := pIsIconic.Call(h)
		out = append(out, window{ID: int(uint32(h)), Title: name, App: appName(winPID(h)), Small: small != 0})
	}
	return out
}

func (w *win) listed(id int) (uintptr, error) {
	for _, x := range w.Windows() {
		if x.ID == id {
			return uintptr(id), nil
		}
	}
	return 0, errors.New("That window is already closed.")
}

func (w *win) ShowWindow(id int) error {
	h, err := w.listed(id)
	if err != nil {
		return err
	}
	if r, _, _ := pIsIconic.Call(h); r != 0 {
		pShowWindow.Call(h, 9) // SW_RESTORE
	}
	front := func() bool { f, _, _ := pForeground.Call(); return f == h }
	for i := 0; i < 3; i++ {
		if pSetForeground.Call(h); front() {
			return nil
		}
		// Windows lets the program that made the last key press bring a window to the front.
		sendKeys([]keyInput{{typ: 1, vk: 0x88}, {typ: 1, vk: 0x88, flags: 2}}) // a key without a meaning
		time.Sleep(40 * time.Millisecond)
	}
	if pSetForeground.Call(h); !front() {
		return errors.New("Windows did not bring that window to the front. Look for it on the taskbar.")
	}
	return nil
}

func (w *win) CloseWindow(id int) error {
	h, err := w.listed(id)
	if err != nil {
		return err
	}
	if r, _, _ := pPostMessage.Call(h, 0x0010, 0, 0); r == 0 {
		return errors.New("That window runs as administrator, so close it at the PC.")
	}
	return nil
}

// ---- waking ----

var wakeInfo struct {
	sync.Mutex
	at   time.Time
	says string
}

// WakeReady asks Windows which devices may wake the PC, now and then.
func (w *win) WakeReady() string {
	wakeInfo.Lock()
	defer wakeInfo.Unlock()
	if time.Since(wakeInfo.at) > time.Minute {
		wakeInfo.at = time.Now()
		go func() {
			v := wakeArmed()
			wakeInfo.Lock()
			wakeInfo.says = v
			wakeInfo.Unlock()
		}()
	}
	return wakeInfo.says
}

func wakeArmed() string {
	dir, err := windows.GetSystemDirectory()
	if err != nil {
		return ""
	}
	c := exec.Command(filepath.Join(dir, "powercfg.exe"), "/devicequery", "wake_armed")
	c.SysProcAttr = &syscall.SysProcAttr{HideWindow: true}
	out, err := c.Output()
	if err != nil {
		return ""
	}
	n := uint32(32 << 10)
	b := make([]byte, n)
	first := (*windows.IpAdapterAddresses)(unsafe.Pointer(&b[0]))
	if err := windows.GetAdaptersAddresses(0, 0, 0, first, &n); err != nil {
		if b = make([]byte, n); err != windows.ERROR_BUFFER_OVERFLOW {
			return ""
		}
		first = (*windows.IpAdapterAddresses)(unsafe.Pointer(&b[0]))
		if windows.GetAdaptersAddresses(0, 0, 0, first, &n) != nil {
			return ""
		}
	}
	for a := first; a != nil; a = a.Next {
		if (a.IfType == 6 || a.IfType == 71) && armed(string(out), windows.UTF16PtrToString(a.Description)) {
			return "yes"
		}
	}
	return "no"
}

func armed(list, adapter string) bool {
	for _, l := range strings.Split(list, "\n") {
		if l = strings.TrimSpace(l); l != "" && strings.EqualFold(l, adapter) {
			return true
		}
	}
	return false
}

// ---- is a phone near ----

// Near asks the phone's Bluetooth for its services. Phones answer that while Bluetooth is on, also in a pocket.
func (w *win) Near(bt string) int {
	if w.BluetoothAddr() == "" || pFindRadio.Find() != nil {
		return -1
	}
	size, radio := uint32(4), uintptr(0)
	f, _, _ := pFindRadio.Call(ptr(&size), ptr(&radio))
	if f == 0 {
		return -1 // Bluetooth is off
	}
	pFindRadioEnd.Call(f)
	windows.CloseHandle(windows.Handle(radio))
	ctx, err := windows.UTF16PtrFromString("(" + bt + ")")
	if err != nil {
		return -1
	}
	l2cap := windows.GUID{Data1: 0x100, Data3: 0x1000, Data4: [8]byte{0x80, 0, 0, 0x80, 0x5F, 0x9B, 0x34, 0xFB}}
	q := &wsaQuerySet{class: &l2cap, namespace: 16, context: ctx}
	q.size = uint32(unsafe.Sizeof(*q))
	var h uintptr
	r, _, _ := pLookupBegin.Call(uintptr(unsafe.Pointer(q)), 0x1000|0x10, ptr(&h)) // ask the phone itself, not the memory of Windows
	runtime.KeepAlive(ctx)
	if int32(r) != 0 {
		return 0
	}
	pLookupEnd.Call(h)
	return 1
}

// ---- what is playing ----

// The media control of Windows is read by a small helper process, so that trouble there cannot stop this program.
type player struct {
	mu    sync.Mutex
	in    io.WriteCloser
	now   *playing
	used  time.Time
	rest  time.Time // do not start it before
	alive bool
}

var media player

func (w *win) Playing() *playing {
	m := &media
	m.mu.Lock()
	defer m.mu.Unlock()
	m.used = time.Now()
	if !m.alive && time.Now().After(m.rest) {
		m.rest = time.Now().Add(10 * time.Minute)
		if err := m.start(); err != nil {
			log.Println("media:", err)
		}
	}
	return m.now
}

func (m *player) start() error {
	exe, err := os.Executable()
	if err != nil {
		return err
	}
	c := exec.Command(exe, "--playing")
	c.SysProcAttr = &syscall.SysProcAttr{HideWindow: true}
	in, err := c.StdinPipe()
	if err != nil {
		return err
	}
	out, err := c.StdoutPipe()
	if err != nil {
		return err
	}
	if err := c.Start(); err != nil {
		return err
	}
	m.in, m.alive = in, true
	quit := make(chan struct{})
	go func() {
		d := json.NewDecoder(out)
		for {
			var p playing
			if d.Decode(&p) != nil {
				break
			}
			m.mu.Lock()
			if m.now = &p; p.Title == "" {
				m.now = nil
			}
			m.mu.Unlock()
		}
		err := c.Wait()
		close(quit)
		m.mu.Lock()
		m.alive, m.now = false, nil
		if err == nil { // it ended because nobody asked any more
			m.rest = time.Time{}
		} else {
			log.Println("media helper:", err)
		}
		m.mu.Unlock()
	}()
	go func() {
		for {
			select {
			case <-quit:
				return
			case <-time.After(5 * time.Second):
			}
			m.mu.Lock()
			old := time.Since(m.used) > 20*time.Second
			m.mu.Unlock()
			if old {
				in.Close() // tells the helper to stop
				return
			}
		}
	}()
	return nil
}

var (
	iidSessions  = windows.GUID{Data1: 0x2050C4EE, Data2: 0x11A0, Data3: 0x57DE, Data4: [8]byte{0xAE, 0xD7, 0xC9, 0x7C, 0x70, 0x33, 0x82, 0x45}}
	iidAsyncInfo = windows.GUID{Data1: 0x36, Data4: [8]byte{0xC0, 0, 0, 0, 0, 0, 0, 0x46}}
)

// runPlaying writes a line whenever the music or video changes, until its input is closed.
func runPlaying() int {
	runtime.LockOSThread()
	go func() { io.Copy(io.Discard, os.Stdin); os.Exit(0) }()
	pCoInit.Call(0, 0)
	const name = "Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager"
	if pRoFactory.Find() != nil {
		return 5
	}
	u, _ := windows.UTF16FromString(name)
	var hs, st, man uintptr
	pStrCreate.Call(ptr(&u[0]), uintptr(len(u)-1), ptr(&hs))
	if r, _, _ := pRoFactory.Call(hs, ptr(&iidSessions), ptr(&st)); int32(r) < 0 || st == 0 {
		return 5 // older than Windows 10 1809
	}
	var op uintptr
	if com(st, 6, ptr(&op)) < 0 { // RequestAsync
		return 5
	}
	if man = result(op); man == 0 {
		return 5
	}
	e := json.NewEncoder(os.Stdout)
	last := playing{Title: "?"}
	for ; ; time.Sleep(1500 * time.Millisecond) {
		if p := nowPlaying(man); p != last {
			if last = p; e.Encode(p) != nil {
				return 0
			}
		}
	}
}

func nowPlaying(man uintptr) (p playing) {
	var ses, op, info uintptr
	if com(man, 6, ptr(&ses)) < 0 || ses == 0 { // GetCurrentSession
		return
	}
	defer unref(ses)
	if com(ses, 9, ptr(&info)) >= 0 && info != 0 { // GetPlaybackInfo
		var v int32
		if com(info, 7, ptr(&v)) >= 0 {
			p.On = v == 4
		}
		unref(info)
	}
	if com(ses, 7, ptr(&op)) < 0 { // TryGetMediaPropertiesAsync
		return
	}
	mp := result(op)
	if mp == 0 {
		return
	}
	defer unref(mp)
	text := func(n int) string {
		var h uintptr
		if com(mp, n, ptr(&h)) < 0 || h == 0 {
			return ""
		}
		defer pStrDelete.Call(h)
		var l uint32
		b, _, _ := pStrBuffer.Call(h, ptr(&l))
		if b == 0 || l > 4096 {
			return ""
		}
		return windows.UTF16ToString(unsafe.Slice((*uint16)(at(b)), l))
	}
	p.Title, p.Artist = text(6), text(9)
	return
}

// result waits for an operation of Windows and returns the object it made.
func result(op uintptr) uintptr {
	if op == 0 {
		return 0
	}
	defer unref(op)
	var ai, out uintptr
	if com(op, 0, ptr(&iidAsyncInfo), ptr(&ai)) < 0 || ai == 0 {
		return 0
	}
	defer unref(ai)
	for i := 0; i < 200; i++ {
		var st int32
		if com(ai, 7, ptr(&st)) < 0 || st > 1 { // failed or cancelled
			return 0
		}
		if st == 1 {
			com(op, 8, ptr(&out)) // GetResults
			return out
		}
		time.Sleep(10 * time.Millisecond)
	}
	return 0
}
