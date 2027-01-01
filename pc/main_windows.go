package main

import (
	"log"
	"math"
	"os"
	"path/filepath"
	"runtime"
	"strconv"
	"strings"
	"time"
	"unsafe"

	"golang.org/x/sys/windows"
)

var (
	shell32           = windows.NewLazySystemDLL("shell32.dll")
	gdi32             = windows.NewLazySystemDLL("gdi32.dll")
	kernel32          = windows.NewLazySystemDLL("kernel32.dll")
	pNotifyIcon       = shell32.NewProc("Shell_NotifyIconW")
	pRegisterClass    = user32.NewProc("RegisterClassExW")
	pCreateWindow     = user32.NewProc("CreateWindowExW")
	pDefWindowProc    = user32.NewProc("DefWindowProcW")
	pGetMessage       = user32.NewProc("GetMessageW")
	pTranslateMessage = user32.NewProc("TranslateMessage")
	pDispatchMessage  = user32.NewProc("DispatchMessageW")
	pPostMessage      = user32.NewProc("PostMessageW")
	pPostQuit         = user32.NewProc("PostQuitMessage")
	pLoadIcon         = user32.NewProc("LoadIconW")
	pCreatePopupMenu  = user32.NewProc("CreatePopupMenu")
	pAppendMenu       = user32.NewProc("AppendMenuW")
	pTrackPopupMenu   = user32.NewProc("TrackPopupMenu")
	pDestroyMenu      = user32.NewProc("DestroyMenu")
	pSetForeground    = user32.NewProc("SetForegroundWindow")
	pGetCursorPos     = user32.NewProc("GetCursorPos")
	pRegisterMsg      = user32.NewProc("RegisterWindowMessageW")
	pSetTimer         = user32.NewProc("SetTimer")
	pKillTimer        = user32.NewProc("KillTimer")
	pShowWindow       = user32.NewProc("ShowWindow")
	pSetWindowPos     = user32.NewProc("SetWindowPos")
	pUpdateLayered    = user32.NewProc("UpdateLayeredWindow")
	pCreateCompatDC   = gdi32.NewProc("CreateCompatibleDC")
	pCreateDIB        = gdi32.NewProc("CreateDIBSection")
	pSelectObject     = gdi32.NewProc("SelectObject")
	pGetModuleHandle  = kernel32.NewProc("GetModuleHandleW")
)

const (
	wmTray   = 0x8001
	wmLaser  = 0x8002
	wmOpenUI = 0x8003
	wmCopy   = 0x004A // WM_COPYDATA, with one path per line
	dotSize  = 56
)

type point struct{ x, y int32 }
type wndClass struct {
	size, style            uint32
	proc                   uintptr
	clsExtra, wndExtra     int32
	inst, icon, cursor, bg uintptr
	menu, name             *uint16
	iconSm                 uintptr
}
type winMsg struct {
	hwnd   uintptr
	msg    uint32
	wp, lp uintptr
	time   uint32
	pt     point
}
type notifyData struct {
	size             uint32
	hwnd             uintptr
	id, flags, cb    uint32
	icon             uintptr
	tip              [128]uint16
	state, stateMask uint32
	info             [256]uint16
	ver              uint32
	title            [64]uint16
	infoFlags        uint32
	guid             windows.GUID
	balloon          uintptr
}

type laserState struct{ hwnd uintptr }

func (w *win) Laser(on bool) {
	v := uintptr(0)
	if on {
		v = 1
	}
	if w.laser.hwnd != 0 {
		pPostMessage.Call(w.laser.hwnd, wmLaser, v, 0)
	}
}

type copyData struct {
	kind uintptr
	size uint32
	data uintptr
}

const copyPaths = 0x50525331

// Notify shows a message from the icon near the clock.
func (w *win) Notify(text string) {
	if w.tray == nil {
		return
	}
	nd := *w.tray
	nd.flags = 0x10
	t, _ := windows.UTF16FromString("Phone Remote")
	copy(nd.title[:], t)
	r := []rune(text)
	if len(r) > 200 {
		r = append(r[:199], '…')
	}
	b, _ := windows.UTF16FromString(string(r))
	copy(nd.info[:len(nd.info)-1], b)
	pNotifyIcon.Call(1, uintptr(unsafe.Pointer(&nd)))
}

func (w *win) OpenPage() {
	if w.laser.hwnd != 0 {
		pPostMessage.Call(w.laser.hwnd, wmOpenUI, 0, 0)
	}
}

// handOver gives the files to the running copy, which may still be starting.
func handOver(paths []string) {
	b, err := windows.UTF16FromString(strings.Join(paths, "\n"))
	if err != nil {
		return
	}
	cd := copyData{copyPaths, uint32(len(b) * 2), uintptr(unsafe.Pointer(&b[0]))}
	for i := 0; i < 50; i++ {
		if h, _, _ := user32.NewProc("FindWindowW").Call(str("PhoneRemoteWindow"), str("Phone Remote")); h != 0 {
			if r, _, _ := user32.NewProc("SendMessageW").Call(h, wmCopy, 0, uintptr(unsafe.Pointer(&cd))); r == 1 {
				break
			}
		}
		time.Sleep(200 * time.Millisecond)
	}
	runtime.KeepAlive(b)
}

func str(s string) uintptr {
	p, _ := windows.UTF16PtrFromString(s)
	return uintptr(unsafe.Pointer(p))
}

// drawDot paints a soft red dot into the see-through overlay window.
func drawDot(hwnd uintptr) {
	dc, _, _ := pCreateCompatDC.Call(0)
	bi := struct {
		size         uint32
		w, h         int32
		planes, bits uint16
		comp, image  uint32
		xp, yp       int32
		used, needed uint32
		colors       uint32
	}{size: 40, w: dotSize, h: -dotSize, planes: 1, bits: 32}
	var px unsafe.Pointer
	bmp, _, _ := pCreateDIB.Call(dc, uintptr(unsafe.Pointer(&bi)), 0, uintptr(unsafe.Pointer(&px)), 0, 0)
	if bmp == 0 {
		return
	}
	pSelectObject.Call(dc, bmp)
	pix := unsafe.Slice((*uint32)(px), dotSize*dotSize)
	for y := 0; y < dotSize; y++ {
		for x := 0; x < dotSize; x++ {
			d := math.Hypot(float64(x)-dotSize/2+.5, float64(y)-dotSize/2+.5)
			a, g := 0.0, 0.0
			switch {
			case d < 5:
				a, g = 1, (5-d)/5*0.85 // hot centre
			case d < 11:
				a = 1
			case d < dotSize/2:
				t := 1 - (d-11)/(dotSize/2-11)
				a = 0.65 * t * t
			}
			r, gb := uint32(255*a), uint32(255*a*(g*0.9+0.08))
			pix[y*dotSize+x] = uint32(255*a)<<24 | r<<16 | gb<<8 | gb
		}
	}
	src, sz, blend := point{}, point{dotSize, dotSize}, uint32(0x01FF0000)
	pUpdateLayered.Call(hwnd, 0, 0, uintptr(unsafe.Pointer(&sz)), dc, uintptr(unsafe.Pointer(&src)), 0, uintptr(unsafe.Pointer(&blend)), 2)
}

func openWindow(url string) {
	if shellOpen("msedge.exe", "--app="+url+" --window-size=920,780") != nil {
		if err := shellOpen(url, ""); err != nil {
			log.Println("open settings:", err)
		}
	}
}

func runWindows(w *win, url string, show bool, offer func([]string)) {
	runtime.LockOSThread()
	inst, _, _ := pGetModuleHandle.Call(0)
	icon, _, _ := pLoadIcon.Call(inst, 1)
	nd := notifyData{id: 1, flags: 1 | 2 | 4, cb: wmTray, icon: icon}
	nd.size = uint32(unsafe.Sizeof(nd))
	tip, _ := windows.UTF16FromString("Phone Remote")
	copy(nd.tip[:], tip)
	restarted, _, _ := pRegisterMsg.Call(str("TaskbarCreated"))
	addIcon := func() { pNotifyIcon.Call(0, uintptr(unsafe.Pointer(&nd))) }
	follow := func(h uintptr) {
		var p point
		pGetCursorPos.Call(uintptr(unsafe.Pointer(&p)))
		pSetWindowPos.Call(h, ^uintptr(0), uintptr(p.x-dotSize/2), uintptr(p.y-dotSize/2), 0, 0, 0x0001|0x0010|0x0040)
	}
	proc := windows.NewCallback(func(h uintptr, m uint32, wp, lp uintptr) uintptr {
		switch {
		case m == wmOpenUI:
			openWindow(url)
			return 0
		case m == wmCopy:
			cd := (*copyData)(unsafe.Pointer(lp))
			if cd.kind != copyPaths || cd.size < 2 || cd.size > 1<<20 {
				return 0
			}
			offer(strings.Split(windows.UTF16ToString(unsafe.Slice((*uint16)(unsafe.Pointer(cd.data)), cd.size/2)), "\n"))
			return 1
		case m == wmLaser:
			if wp == 1 {
				follow(h)
				pSetTimer.Call(h, 1, 10, 0)
			} else {
				pKillTimer.Call(h, 1)
				pShowWindow.Call(h, 0)
			}
			return 0
		case m == 0x0113: // WM_TIMER
			follow(h)
			return 0
		case m == uint32(restarted) && h == nd.hwnd:
			addIcon()
			return 0
		case m == wmTray && (lp&0xFFFF == 0x0202 || lp&0xFFFF == 0x0405): // the icon or its message was clicked
			openWindow(url)
			return 0
		case m == wmTray && lp&0xFFFF == 0x0205:
			menu, _, _ := pCreatePopupMenu.Call()
			pAppendMenu.Call(menu, 0, 1, str("Open Phone Remote"))
			pAppendMenu.Call(menu, 0x800, 0, 0)
			pAppendMenu.Call(menu, 0, 2, str("Quit"))
			var p point
			pGetCursorPos.Call(uintptr(unsafe.Pointer(&p)))
			pSetForeground.Call(h)
			c, _, _ := pTrackPopupMenu.Call(menu, 0x100|0x2, uintptr(p.x), uintptr(p.y), 0, h, 0)
			pDestroyMenu.Call(menu)
			if c == 1 {
				openWindow(url)
			} else if c == 2 {
				pNotifyIcon.Call(2, uintptr(unsafe.Pointer(&nd)))
				pPostQuit.Call(0)
			}
			return 0
		}
		r, _, _ := pDefWindowProc.Call(h, uintptr(m), wp, lp)
		return r
	})
	wc := wndClass{proc: proc, inst: inst, icon: icon}
	wc.size = uint32(unsafe.Sizeof(wc))
	wc.name, _ = windows.UTF16PtrFromString("PhoneRemoteWindow")
	if r, _, e := pRegisterClass.Call(uintptr(unsafe.Pointer(&wc))); r == 0 {
		log.Fatal("window class: ", e)
	}
	cls := uintptr(unsafe.Pointer(wc.name))
	nd.hwnd, _, _ = pCreateWindow.Call(0, cls, str("Phone Remote"), 0, 0, 0, 0, 0, 0, 0, inst, 0)
	addIcon()
	tray := nd
	w.tray = &tray
	// Topmost, see-through to clicks, never takes focus, not in the taskbar.
	w.laser.hwnd, _, _ = pCreateWindow.Call(0x00080000|0x20|0x8|0x80|0x08000000, cls, str("Phone Remote pointer"), 0x80000000, 0, 0, dotSize, dotSize, 0, 0, inst, 0)
	drawDot(w.laser.hwnd)
	if show {
		openWindow(url)
	}
	var m winMsg
	for {
		r, _, _ := pGetMessage.Call(uintptr(unsafe.Pointer(&m)), 0, 0, 0)
		if int32(r) <= 0 {
			return
		}
		pTranslateMessage.Call(uintptr(unsafe.Pointer(&m)))
		pDispatchMessage.Call(uintptr(unsafe.Pointer(&m)))
	}
}

func main() {
	if len(os.Args) > 1 && os.Args[1] == "--service" {
		runService()
		return
	}
	if len(os.Args) > 1 && os.Args[1] == "--playing" {
		os.Exit(runPlaying())
	}
	if len(os.Args) > 1 && os.Args[1] == "--wake" {
		(&win{}).Key("space", nil)
		return
	}
	if len(os.Args) > 1 && os.Args[1] == "--input" {
		if runInput() != nil {
			os.Exit(3)
		}
		return
	}
	if len(os.Args) == 4 && os.Args[1] == "--admin-windows" {
		if setInputAllowed(os.Args[3], os.Args[2] == "on") != nil {
			os.Exit(4)
		}
		return
	}
	if len(os.Args) == 4 && os.Args[1] == "--lock-screen" {
		if setAllowed(lockKey, os.Args[3], os.Args[2] == "on") != nil {
			os.Exit(4)
		}
		return
	}
	if len(os.Args) == 3 && os.Args[1] == "--lock-input" {
		if runLockInput(os.Args[2]) != nil {
			os.Exit(3)
		}
		return
	}
	background := len(os.Args) > 1 && os.Args[1] == "--background"
	var send []string
	if len(os.Args) > 1 && os.Args[1] == "--send" {
		background, send = true, os.Args[2:]
	}
	name, _ := windows.UTF16PtrFromString(`Local\PhoneRemoteAgent`)
	if _, err := windows.CreateMutex(nil, false, name); err == windows.ERROR_ALREADY_EXISTS {
		if send != nil {
			handOver(send)
		} else if !background { // ask the running copy to show its window
			f := user32.NewProc("FindWindowW")
			h, _, _ := f.Call(str("PhoneRemoteWindow"), str("Phone Remote"))
			pid := uint32(0)
			user32.NewProc("GetWindowThreadProcessId").Call(h, uintptr(unsafe.Pointer(&pid)))
			user32.NewProc("AllowSetForegroundWindow").Call(uintptr(pid))
			pPostMessage.Call(h, wmOpenUI, 0, 0)
		}
		return
	}
	dir := dataDir()
	if err := os.MkdirAll(dir, 0700); err != nil {
		fatal(err)
	}
	lp := filepath.Join(dir, "log.txt")
	if st, err := os.Stat(lp); err == nil && st.Size() > 1<<20 {
		os.Rename(lp, lp+".old")
	}
	if f, err := os.OpenFile(lp, os.O_CREATE|os.O_APPEND|os.O_WRONLY, 0600); err == nil {
		log.SetOutput(f)
	}
	log.Println("Phone Remote", version, "started")
	port := portNumber()
	w := &win{}
	s, err := newServer(w, dir, port)
	if err != nil {
		fatal(err)
	}
	go w.shareWithService(s)
	go elevated.loop()
	go lockLoop()
	w.hooks.c = &s.cross
	go s.listen()
	go s.linkLoop()
	go s.relayLoop(s.relayCfg)
	go w.listenBluetooth(s.serve)
	os.RemoveAll(s.updateDir()) // the setup file of the last update
	go s.updateLoop(time.Minute, 6*time.Hour)
	url, err := s.startUI()
	if err != nil {
		fatal(err)
	}
	if os.Getenv("PHONEREMOTE_PRINT_URL") != "" {
		os.WriteFile(filepath.Join(dir, "url.txt"), []byte(url), 0600)
	}
	if send != nil {
		s.offerFiles(send)
	}
	runWindows(w, url, !background, s.offerFiles)
}

func portNumber() int {
	if p, err := strconv.Atoi(os.Getenv("PHONEREMOTE_PORT")); err == nil && p > 0 {
		return p
	}
	return defaultPort
}

func fatal(err error) {
	log.Println("stopped:", err)
	m, _ := windows.UTF16PtrFromString(err.Error())
	c, _ := windows.UTF16PtrFromString("Phone Remote could not start")
	windows.MessageBox(0, m, c, windows.MB_ICONERROR)
	os.Exit(1)
}
