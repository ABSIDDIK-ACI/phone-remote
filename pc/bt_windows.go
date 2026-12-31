package main

// Bluetooth Classic serial (RFCOMM) listener on the Windows sockets API.
import (
	"encoding/binary"
	"fmt"
	"io"
	"log"
	"runtime"
	"sync"
	"time"
	"unsafe"

	"golang.org/x/sys/windows"
)

var (
	ws2          = windows.NewLazySystemDLL("ws2_32.dll")
	pSocket      = ws2.NewProc("socket")
	pBind        = ws2.NewProc("bind")
	pListen      = ws2.NewProc("listen")
	pAccept      = ws2.NewProc("accept")
	pGetsockname = ws2.NewProc("getsockname")
	pRecv        = ws2.NewProc("recv")
	pSend        = ws2.NewProc("send")
	pShutdown    = ws2.NewProc("shutdown")
	pCloseSocket = ws2.NewProc("closesocket")
	pSetService  = ws2.NewProc("WSASetServiceW")
	bthprops     = windows.NewLazySystemDLL("bthprops.cpl")
	pIsDisc      = bthprops.NewProc("BluetoothIsDiscoverable")
	pSetDisc     = bthprops.NewProc("BluetoothEnableDiscovery")
	pIncoming    = bthprops.NewProc("BluetoothEnableIncomingConnections")
)

// Must match SERVICE in the phone app.
var btService = windows.GUID{Data1: 0x5e1f0a92, Data2: 0x7c34, Data3: 0x4b0e, Data4: [8]byte{0x9d, 0x61, 0x2f, 0x8a, 0x43, 0xc7, 0x15, 0xe0}}

const btAddrLen = 30 // SOCKADDR_BTH is packed: family 2, address 8, GUID 16, port 4

type btState struct {
	mu   sync.Mutex
	addr string
}

func (w *win) BluetoothAddr() string {
	w.bt.mu.Lock()
	defer w.bt.mu.Unlock()
	return w.bt.addr
}

type btConn struct {
	s    uintptr
	peer string
	once sync.Once
}

func (c *btConn) Peer() string { return c.peer }

func (c *btConn) Read(b []byte) (int, error) {
	if len(b) == 0 {
		return 0, nil
	}
	n, _, e := pRecv.Call(c.s, uintptr(unsafe.Pointer(&b[0])), uintptr(len(b)), 0)
	if int32(n) < 0 {
		return 0, e
	}
	if n == 0 {
		return 0, io.EOF
	}
	return int(int32(n)), nil
}

func (c *btConn) Write(b []byte) (int, error) {
	t := 0
	for t < len(b) {
		n, _, e := pSend.Call(c.s, uintptr(unsafe.Pointer(&b[t])), uintptr(len(b)-t), 0)
		if int32(n) <= 0 {
			return t, e
		}
		t += int(int32(n))
	}
	return t, nil
}

func (c *btConn) Close() error {
	c.once.Do(func() { pShutdown.Call(c.s, 2); pCloseSocket.Call(c.s) })
	return nil
}

type socketAddress struct {
	addr uintptr
	n    int32
}
type csaddrInfo struct {
	local, remote   socketAddress
	sockType, proto int32
}
type wsaQuerySet struct {
	size      uint32
	name      *uint16
	class     *windows.GUID
	version   uintptr
	comment   *uint16
	namespace uint32
	provider  *windows.GUID
	context   *uint16
	nProto    uint32
	protos    uintptr
	query     *uint16
	nAddrs    uint32
	addrs     *csaddrInfo
	flags     uint32
	blob      uintptr
}

// Discoverable makes the PC visible for pairing, then puts the setting back if it was off.
func (w *win) Discoverable(d time.Duration) {
	if w.BluetoothAddr() == "" || pIsDisc.Find() != nil || pSetDisc.Find() != nil {
		return
	}
	if on, _, _ := pIsDisc.Call(0); on != 0 {
		return
	}
	pSetDisc.Call(0, 1)
	time.AfterFunc(d, func() { pSetDisc.Call(0, 0) })
}

func (w *win) setBT(a string) {
	w.bt.mu.Lock()
	w.bt.addr = a
	w.bt.mu.Unlock()
}

// listenBluetooth keeps trying, so switching Bluetooth on later just works.
func (w *win) listenBluetooth(serve func(io.ReadWriteCloser, string)) {
	last := ""
	for {
		if !w.Active() {
			time.Sleep(time.Second)
			continue
		}
		err := w.btOnce(serve)
		w.setBT("")
		if m := fmt.Sprint(err); m != last {
			log.Println("Bluetooth is not available:", m)
			last = m
		}
		if w.atBoot != nil {
			time.Sleep(2 * time.Second) // the radio may still be starting
		} else {
			time.Sleep(10 * time.Second)
		}
	}
}

func btText(b []byte) string {
	return fmt.Sprintf("%02X:%02X:%02X:%02X:%02X:%02X", b[5], b[4], b[3], b[2], b[1], b[0])
}

func (w *win) btOnce(serve func(io.ReadWriteCloser, string)) error {
	s, _, e := pSocket.Call(32, 1, 3)
	if s == ^uintptr(0) {
		return e
	}
	var once sync.Once
	closeIt := func() { once.Do(func() { pCloseSocket.Call(s) }) }
	defer closeIt()
	var a [btAddrLen]byte
	a[0] = 32
	binary.LittleEndian.PutUint32(a[26:], 0xFFFFFFFF)
	if r, _, e := pBind.Call(s, uintptr(unsafe.Pointer(&a[0])), btAddrLen); int32(r) != 0 {
		return e
	}
	n := int32(btAddrLen)
	if r, _, e := pGetsockname.Call(s, uintptr(unsafe.Pointer(&a[0])), uintptr(unsafe.Pointer(&n))); int32(r) != 0 {
		return e
	}
	if r, _, e := pListen.Call(s, 4); int32(r) != 0 {
		return e
	}
	name, _ := windows.UTF16PtrFromString("Phone Remote")
	ci := &csaddrInfo{local: socketAddress{uintptr(unsafe.Pointer(&a[0])), btAddrLen}, sockType: 1, proto: 3}
	q := &wsaQuerySet{name: name, class: &btService, namespace: 16, nAddrs: 1, addrs: ci}
	q.size = uint32(unsafe.Sizeof(*q))
	var pin runtime.Pinner
	pin.Pin(&a[0])
	defer pin.Unpin()
	if r, _, e := pSetService.Call(uintptr(unsafe.Pointer(q)), 0, 0); int32(r) != 0 {
		return e
	}
	defer pSetService.Call(uintptr(unsafe.Pointer(q)), 2, 0)
	w.setBT(btText(a[2:8]))
	log.Println("Bluetooth ready")
	if pIncoming.Find() == nil {
		pIncoming.Call(0, 1)
	}
	over := make(chan struct{})
	defer close(over)
	go func() { // stop when another Windows user takes the screen
		for w.Active() {
			select {
			case <-over:
				return
			case <-time.After(time.Second):
			}
		}
		closeIt()
	}()
	for {
		var from [btAddrLen]byte
		n := int32(btAddrLen)
		c, _, e := pAccept.Call(s, uintptr(unsafe.Pointer(&from[0])), uintptr(unsafe.Pointer(&n)))
		if c == ^uintptr(0) {
			return e
		}
		go serve(&btConn{s: c, peer: btText(from[2:8])}, "Bluetooth")
	}
}
