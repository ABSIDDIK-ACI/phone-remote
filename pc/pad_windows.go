package main

import (
	"errors"
	"unsafe"

	"golang.org/x/sys/windows"
)

// The Xbox controller comes from ViGEmBus, a separate free driver (BSD licence, Nefarius Software
// Solutions). It is not part of Phone Remote; the settings page tells where to get it. The driver
// takes the controller away by itself when the handle is closed, also after a crash.
const (
	vigemPlugIn  = 0x2AA004
	vigemUnplug  = 0x2AA008
	vigemVersion = 0x2AA00C
	vigemReady   = 0x2AA010
	vigemReport  = 0x2AA808
)

var vigemGUID = windows.GUID{Data1: 0x96E42B22, Data2: 0xF5E9, Data3: 0x42F8, Data4: [8]byte{0xB0, 0x43, 0xED, 0x0F, 0x93, 0x2F, 0x01, 0x4F}}

type vigemTarget struct { // plug in; the first two fields alone serve the other calls
	size, serial    uint32
	kind            int32 // 0 is an Xbox 360 controller
	vendor, product uint16
}

type vigemState struct {
	size, serial   uint32
	buttons        uint16
	lt, rt         uint8
	lx, ly, rx, ry int16
}

type vigemPad struct {
	h      windows.Handle
	serial uint32
}

func vigemPaths() []string {
	l, err := windows.CM_Get_Device_Interface_List("", &vigemGUID, windows.CM_GET_DEVICE_INTERFACE_LIST_PRESENT)
	if err != nil {
		return nil
	}
	out := []string{}
	for _, p := range l {
		if p != "" {
			out = append(out, p)
		}
	}
	return out
}

func (w *win) PadDriver() bool { return len(vigemPaths()) > 0 }

func (v *vigemPad) call(code uint32, p unsafe.Pointer, n uintptr) error {
	var got uint32
	return windows.DeviceIoControl(v.h, code, (*byte)(p), uint32(n), nil, 0, &got, nil)
}

func (w *win) NewPad() (padDevice, error) {
	for _, p := range vigemPaths() {
		name, err := windows.UTF16PtrFromString(p)
		if err != nil {
			continue
		}
		h, err := windows.CreateFile(name, windows.GENERIC_READ|windows.GENERIC_WRITE, windows.FILE_SHARE_READ|windows.FILE_SHARE_WRITE, nil, windows.OPEN_EXISTING, windows.FILE_ATTRIBUTE_NORMAL, 0)
		if err != nil {
			continue
		}
		v := &vigemPad{h: h}
		if v.call(vigemVersion, unsafe.Pointer(&[2]uint32{8, 1}), 8) == nil {
			for v.serial = 1; v.serial < 64; v.serial++ { // the first free place
				t := vigemTarget{serial: v.serial, vendor: 0x045E, product: 0x028E}
				t.size = uint32(unsafe.Sizeof(t))
				if v.call(vigemPlugIn, unsafe.Pointer(&t), unsafe.Sizeof(t)) == nil {
					v.call(vigemReady, unsafe.Pointer(&[2]uint32{8, v.serial}), 8) // drivers before 1.17 do not know this
					return v, nil
				}
			}
		}
		windows.CloseHandle(h)
	}
	return nil, errors.New("The Xbox controller could not start, so games see the keyboard and mouse. Check the driver on the PC.")
}

func (v *vigemPad) Set(s padState) error {
	r := vigemState{serial: v.serial, buttons: s.buttons, lt: s.lt, rt: s.rt, lx: s.lx, ly: s.ly, rx: s.rx, ry: s.ry}
	r.size = uint32(unsafe.Sizeof(r))
	return v.call(vigemReport, unsafe.Pointer(&r), unsafe.Sizeof(r))
}

func (v *vigemPad) Close() {
	v.call(vigemUnplug, unsafe.Pointer(&[2]uint32{8, v.serial}), 8)
	windows.CloseHandle(v.h)
}

var pMapKey = user32.NewProc("MapVirtualKeyW")

// Hold presses or releases one key the way a keyboard does. Many games look at the place of the
// key and not at its letter, so both are given.
func (w *win) Hold(k string, down bool) {
	v, ok := keyCode(k)
	if !ok {
		return
	}
	sc, _, _ := pMapKey.Call(uintptr(v&0xFF), 0)
	i := keyInput{typ: 1, vk: v & 0xFF, sc: uint16(sc), flags: uint32(v >> 8)}
	if !down {
		i.flags |= 2
	}
	sendKeys([]keyInput{i})
}
