package main

// Follows this PC's own mouse and keyboard while another PC of the desk is connected.
import (
	"image"
	"log"
	"runtime"
	"sync"
	"time"
	"unsafe"

	"golang.org/x/sys/windows"
)

var (
	pSetHook      = user32.NewProc("SetWindowsHookExW")
	pUnhook       = user32.NewProc("UnhookWindowsHookEx")
	pNextHook     = user32.NewProc("CallNextHookEx")
	pPostThread   = user32.NewProc("PostThreadMessageW")
	pPeekMessage  = user32.NewProc("PeekMessageW")
	pRegisterClip = user32.NewProc("RegisterClipboardFormatW")
	pClipHas      = user32.NewProc("IsClipboardFormatAvailable")
)

type hooks struct {
	c      *crossing
	mu     sync.Mutex
	thread uint32

	scrMu sync.Mutex
	scr   []image.Rectangle
	scrAt time.Time
}

// Monitors is asked for with every mouse move, so the answer is kept for a moment.
func (w *win) Monitors() []image.Rectangle {
	h := &w.hooks
	h.scrMu.Lock()
	defer h.scrMu.Unlock()
	if time.Since(h.scrAt) > time.Second {
		h.scr = nil
		for _, m := range monitors() {
			h.scr = append(h.scr, image.Rect(int(m.l), int(m.t), int(m.r), int(m.b)))
		}
		h.scrAt = time.Now()
	}
	return h.scr
}

func (w *win) Cursor() image.Point {
	var p point
	pGetCursorPos.Call(uintptr(unsafe.Pointer(&p)))
	return image.Pt(int(p.x), int(p.y))
}

func (w *win) Place(x, y int) {
	get := func(i uintptr) int { v, _, _ := pMetrics.Call(i); return int(int32(v)) }
	vx, vy, vw, vh := get(76), get(77), get(78), get(79)
	if vw < 2 || vh < 2 {
		return
	}
	sendMouse(mouseInput{dx: int32(((x-vx)*65536 + 32768) / vw), dy: int32(((y-vy)*65536 + 32768) / vh), flags: 1 | 0x8000 | 0x4000})
}

// extended keys by their Windows code, for keys that came from the page, which knows no scan code.
var extended = map[int]bool{0x21: true, 0x22: true, 0x23: true, 0x24: true, 0x25: true, 0x26: true, 0x27: true, 0x28: true, 0x2D: true, 0x2E: true, 0x5B: true, 0x5C: true, 0x5D: true, 0x6F: true, 0xA3: true, 0xA5: true}

func (w *win) RawKey(vk, scan int, ext, down bool) {
	k := keyInput{typ: 1, vk: uint16(vk), sc: uint16(scan)}
	if scan == 0 {
		v, _, _ := pMapKey.Call(uintptr(vk), 0)
		k.sc = uint16(v)
		ext = ext || extended[vk]
	}
	if ext {
		k.flags |= 1
	}
	if !down {
		k.flags |= 2
	}
	sendKeys([]keyInput{k})
}

// ClipShare leaves out what its program marked as not for clipboard history, as password managers do.
func (w *win) ClipShare() (string, error) {
	for _, n := range []string{"ExcludeClipboardContentFromMonitorProcessing", "Clipboard Viewer Ignore"} {
		if f, _, _ := pRegisterClip.Call(str(n)); f != 0 {
			if r, _, _ := pClipHas.Call(f); r != 0 {
				return "", nil
			}
		}
	}
	return w.ClipGet()
}

func (w *win) Watch(on bool) {
	h := &w.hooks
	h.mu.Lock()
	defer h.mu.Unlock()
	if h.c == nil || on == (h.thread != 0) {
		return
	}
	if !on {
		pPostThread.Call(uintptr(h.thread), 0x0012, 0, 0) // WM_QUIT
		h.thread = 0
		return
	}
	id := make(chan uint32)
	go h.run(id)
	h.thread = <-id
}

type mouseHook struct {
	pt          point
	data, flags uint32
	time        uint32
	extra       uintptr
}

type keyHook struct {
	vk, scan, flags, time uint32
	extra                 uintptr
}

// Windows allows only a limited number of callbacks, so these are made once.
var hookNow *crossing

var mouseProc = sync.OnceValue(func() uintptr {
	return windows.NewCallback(func(n int, wp, lp uintptr) uintptr {
		if n == 0 && hookMouse(hookNow, uint32(wp), (*mouseHook)(at(lp))) {
			return 1
		}
		r, _, _ := pNextHook.Call(0, uintptr(n), wp, lp)
		return r
	})
})

var keyProc = sync.OnceValue(func() uintptr {
	return windows.NewCallback(func(n int, wp, lp uintptr) uintptr {
		if k := (*keyHook)(at(lp)); n == 0 && k.flags&0x10 == 0 && k.vk != 0xE7 && hookNow.key(int(k.vk), int(k.scan), k.flags&1 != 0, k.flags&0x80 == 0) {
			return 1
		}
		r, _, _ := pNextHook.Call(0, uintptr(n), wp, lp)
		return r
	})
})

// hookMouse looks only at real mice. What this program or another one moves is left alone.
func hookMouse(c *crossing, what uint32, m *mouseHook) bool {
	if m.flags&1 != 0 {
		return false
	}
	hi := int(int16(m.data >> 16))
	side := "x1"
	if hi == 2 {
		side = "x2"
	}
	switch what {
	case 0x200:
		var p point
		pGetCursorPos.Call(uintptr(unsafe.Pointer(&p)))
		return c.mouseMove(int(m.pt.x-p.x), int(m.pt.y-p.y))
	case 0x201, 0x202:
		return c.mouseButton("l", what == 0x201)
	case 0x204, 0x205:
		return c.mouseButton("r", what == 0x204)
	case 0x207, 0x208:
		return c.mouseButton("m", what == 0x207)
	case 0x20B, 0x20C:
		return c.mouseButton(side, what == 0x20B)
	case 0x20A:
		return c.mouseWheel(0, hi)
	case 0x20E:
		return c.mouseWheel(hi, 0)
	}
	return false
}

func (h *hooks) run(id chan uint32) {
	runtime.LockOSThread()
	defer runtime.UnlockOSThread()
	var m winMsg
	pPeekMessage.Call(uintptr(unsafe.Pointer(&m)), 0, 0, 0, 0) // makes the queue that WM_QUIT needs
	hookNow = h.c
	id <- windows.GetCurrentThreadId()
	inst, _, _ := pGetModuleHandle.Call(0)
	a, _, e1 := pSetHook.Call(14, mouseProc(), inst, 0)
	b, _, e2 := pSetHook.Call(13, keyProc(), inst, 0)
	if a == 0 || b == 0 {
		log.Println("mouse and keyboard cannot be followed:", e1, e2)
	}
	for {
		r, _, _ := pGetMessage.Call(uintptr(unsafe.Pointer(&m)), 0, 0, 0)
		if int32(r) <= 0 {
			break
		}
	}
	pUnhook.Call(a)
	pUnhook.Call(b)
}
