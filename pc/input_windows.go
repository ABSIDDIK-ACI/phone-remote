package main

import (
	"errors"
	"unicode/utf16"
	"unsafe"

	"golang.org/x/sys/windows"
)

var (
	user32     = windows.NewLazySystemDLL("user32.dll")
	pSendInput = user32.NewProc("SendInput")
	pLockWS    = user32.NewProc("LockWorkStation")
)

type mouseInput struct {
	typ, _      uint32
	dx, dy      int32
	data, flags uint32
	time, _     uint32
	extra       uintptr
}

type keyInput struct {
	typ, _ uint32
	vk, sc uint16
	flags  uint32
	time   uint32
	_      uint32
	extra  uintptr
	_      [8]byte
}

func sendNow(p unsafe.Pointer, n int) { pSendInput.Call(uintptr(n), uintptr(p), inputSize) }

// sendInput goes through the helper when administrator windows or the lock screen may be controlled.
func sendInput(p unsafe.Pointer, n int) {
	if !lockScreen.send(p, n) && !elevated.send(p, n) {
		sendNow(p, n)
	}
}

func sendMouse(m mouseInput) { sendInput(unsafe.Pointer(&m), 1) }

func sendKeys(ks []keyInput) {
	if len(ks) > 0 {
		sendInput(unsafe.Pointer(&ks[0]), len(ks))
	}
}

func (w *win) Move(dx, dy int) { sendMouse(mouseInput{dx: int32(dx), dy: int32(dy), flags: 1}) }

func (w *win) Button(b string, down bool) {
	if b == "x1" || b == "x2" { // the two at the side
		m := mouseInput{data: uint32(b[1] - '0'), flags: 0x80}
		if !down {
			m.flags = 0x100
		}
		sendMouse(m)
		return
	}
	f := map[string]uint32{"l": 2, "r": 8, "m": 0x20}[b]
	if f == 0 {
		return
	}
	if !down {
		f *= 2
	}
	sendMouse(mouseInput{flags: f})
}

func (w *win) Scroll(dx, dy int) {
	if dy != 0 {
		sendMouse(mouseInput{data: uint32(int32(dy)), flags: 0x800})
	}
	if dx != 0 {
		sendMouse(mouseInput{data: uint32(int32(dx)), flags: 0x1000})
	}
}

func (w *win) Text(s string) {
	var ks []keyInput
	for _, u := range utf16.Encode([]rune(s)) {
		if u == '\r' {
			continue
		}
		if u == '\n' {
			ks = append(ks, keyInput{typ: 1, vk: 0x0D}, keyInput{typ: 1, vk: 0x0D, flags: 2})
			continue
		}
		ks = append(ks, keyInput{typ: 1, sc: u, flags: 4}, keyInput{typ: 1, sc: u, flags: 6})
	}
	sendKeys(ks)
}

// Virtual key codes; the high bit marks an extended key.
var keys = map[string]uint16{
	"enter": 0x0D, "backspace": 0x08, "tab": 0x09, "esc": 0x1B, "space": 0x20, "delete": 0x12E, "insert": 0x12D,
	"left": 0x125, "up": 0x126, "right": 0x127, "down": 0x128, "home": 0x124, "end": 0x123, "pgup": 0x121, "pgdn": 0x122,
	"win": 0x15B, "ctrl": 0x11, "alt": 0x12, "shift": 0x10, "menu": 0x15D, "printscreen": 0x12C,
	"mute": 0x1AD, "voldown": 0x1AE, "volup": 0x1AF, "next": 0x1B0, "prev": 0x1B1, "stop": 0x1B2, "play": 0x1B3,
	"plus": 0xBB, "minus": 0xBD, "period": 0xBE,
	"f1": 0x70, "f2": 0x71, "f3": 0x72, "f4": 0x73, "f5": 0x74, "f6": 0x75, "f7": 0x76, "f8": 0x77, "f9": 0x78, "f10": 0x79, "f11": 0x7A, "f12": 0x7B,
}

func keyCode(k string) (uint16, bool) {
	if len(k) == 1 {
		c := k[0]
		if c >= 'a' && c <= 'z' {
			return uint16(c - 32), true
		}
		if c >= '0' && c <= '9' {
			return uint16(c), true
		}
	}
	v, ok := keys[k]
	return v, ok
}

func (w *win) Key(name string, mods []string) error {
	var down []keyInput
	for _, k := range append(append([]string{}, mods...), name) {
		v, ok := keyCode(k)
		if !ok {
			return errors.New("Unknown key: " + k)
		}
		down = append(down, keyInput{typ: 1, vk: v & 0xFF, flags: uint32(v >> 8)})
	}
	all := append([]keyInput{}, down...)
	for i := len(down) - 1; i >= 0; i-- {
		k := down[i]
		k.flags |= 2
		all = append(all, k)
	}
	sendKeys(all)
	return nil
}
