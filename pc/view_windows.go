package main

import (
	"image"
	"sort"
	"sync"
	"unsafe"

	"golang.org/x/sys/windows"
)

var (
	pEnumMonitors = user32.NewProc("EnumDisplayMonitors")
	pGetDC        = user32.NewProc("GetDC")
	pReleaseDC    = user32.NewProc("ReleaseDC")
	pMetrics      = user32.NewProc("GetSystemMetrics")
	pCursorInfo   = user32.NewProc("GetCursorInfo")
	pIconInfo     = user32.NewProc("GetIconInfo")
	pDrawIcon     = user32.NewProc("DrawIconEx")
	pStretchBlt   = gdi32.NewProc("StretchBlt")
	pBitBlt       = gdi32.NewProc("BitBlt")
	pSetStretch   = gdi32.NewProc("SetStretchBltMode")
	pSetBrushOrg  = gdi32.NewProc("SetBrushOrgEx")
	pDeleteDC     = gdi32.NewProc("DeleteDC")
	pDeleteObject = gdi32.NewProc("DeleteObject")
	pGdiFlush     = gdi32.NewProc("GdiFlush")
	monMu         sync.Mutex
	monList       []rect
	monProc       = sync.OnceValue(func() uintptr {
		return windows.NewCallback(func(_, _ uintptr, r *rect, _ uintptr) uintptr { monList = append(monList, *r); return 1 })
	})
)

type rect struct{ l, t, r, b int32 }

// monitors lists the screens, the main one first.
func monitors() []rect {
	monMu.Lock()
	defer monMu.Unlock()
	monList = nil
	pEnumMonitors.Call(0, 0, monProc(), 0)
	main := func(r rect) bool { return r.l == 0 && r.t == 0 }
	sort.SliceStable(monList, func(i, j int) bool { return main(monList[i]) && !main(monList[j]) })
	return monList
}

func (w *win) Screens() int { return len(monitors()) }

// Grab copies one screen with the mouse pointer on it, made smaller when its longer side is over side.
func (w *win) Grab(n, side int) (*image.RGBA, error) {
	l := monitors()
	if len(l) == 0 {
		return nil, errNoView
	}
	m := l[min(n, len(l)-1)]
	sw, sh := int(m.r-m.l), int(m.b-m.t)
	if sw <= 0 || sh <= 0 {
		return nil, errNoView
	}
	dw, dh := sw, sh
	if k := max(sw, sh); k > side {
		dw, dh = max(1, sw*side/k), max(1, sh*side/k)
	}
	scr, _, _ := pGetDC.Call(0)
	if scr == 0 {
		return nil, errNoView
	}
	defer pReleaseDC.Call(0, scr)
	dc, _, _ := pCreateCompatDC.Call(scr)
	defer pDeleteDC.Call(dc)
	bi := struct {
		size         uint32
		w, h         int32
		planes, bits uint16
		comp, image  uint32
		xp, yp       int32
		used, needed uint32
		colors       uint32
	}{size: 40, w: int32(dw), h: int32(-dh), planes: 1, bits: 32}
	var px unsafe.Pointer
	bmp, _, _ := pCreateDIB.Call(dc, uintptr(unsafe.Pointer(&bi)), 0, uintptr(unsafe.Pointer(&px)), 0, 0)
	if bmp == 0 {
		return nil, errNoView
	}
	defer pDeleteObject.Call(bmp)
	old, _, _ := pSelectObject.Call(dc, bmp)
	defer pSelectObject.Call(dc, old)
	var ok uintptr
	if dw == sw {
		ok, _, _ = pBitBlt.Call(dc, 0, 0, uintptr(dw), uintptr(dh), scr, uintptr(m.l), uintptr(m.t), 0x00CC0020)
	} else {
		pSetStretch.Call(dc, 4) // smooth
		pSetBrushOrg.Call(dc, 0, 0, 0)
		ok, _, _ = pStretchBlt.Call(dc, 0, 0, uintptr(dw), uintptr(dh), scr, uintptr(m.l), uintptr(m.t), uintptr(sw), uintptr(sh), 0x00CC0020)
	}
	if ok == 0 {
		return nil, errNoView
	}
	drawPointer(dc, m, dw, sw)
	pGdiFlush.Call()
	im := image.NewRGBA(image.Rect(0, 0, dw, dh))
	src := unsafe.Slice((*byte)(px), dw*dh*4)
	for i := 0; i < len(src); i += 4 {
		im.Pix[i], im.Pix[i+1], im.Pix[i+2], im.Pix[i+3] = src[i+2], src[i+1], src[i], 255
	}
	return im, nil
}

func drawPointer(dc uintptr, m rect, dw, sw int) {
	ci := struct {
		size, flags uint32
		icon        uintptr
		at          point
	}{}
	ci.size = uint32(unsafe.Sizeof(ci))
	if r, _, _ := pCursorInfo.Call(uintptr(unsafe.Pointer(&ci))); r == 0 || ci.flags&1 == 0 || ci.icon == 0 {
		return
	}
	ii := struct {
		icon        int32
		hotX, hotY  uint32
		mask, color uintptr
	}{}
	if r, _, _ := pIconInfo.Call(ci.icon, uintptr(unsafe.Pointer(&ii))); r != 0 {
		if ii.mask != 0 {
			pDeleteObject.Call(ii.mask)
		}
		if ii.color != 0 {
			pDeleteObject.Call(ii.color)
		}
	}
	x := int(ci.at.x-m.l)*dw/sw - int(ii.hotX)
	y := int(ci.at.y-m.t)*dw/sw - int(ii.hotY)
	pDrawIcon.Call(dc, uintptr(x), uintptr(y), ci.icon, 0, 0, 0, 0, 3)
}

// PointAt moves the pointer to a place on one screen, given as parts of its width and height.
func (w *win) PointAt(n int, fx, fy float64) {
	l := monitors()
	if len(l) == 0 {
		return
	}
	m := l[min(n, len(l)-1)]
	get := func(i uintptr) int { v, _, _ := pMetrics.Call(i); return int(int32(v)) }
	vx, vy, vw, vh := get(76), get(77), get(78), get(79)
	if vw < 2 || vh < 2 {
		return
	}
	x := int(m.l) + int(fx*float64(m.r-m.l-1)+.5) - vx
	y := int(m.t) + int(fy*float64(m.b-m.t-1)+.5) - vy
	// Windows turns these numbers back into a pixel by rounding down, so aim at the middle of it.
	sendMouse(mouseInput{dx: int32((x*65536 + 32768) / vw), dy: int32((y*65536 + 32768) / vh), flags: 1 | 0x8000 | 0x4000})
}
