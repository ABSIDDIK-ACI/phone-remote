package main

import (
	"io"
	"os"
	"path/filepath"
	"testing"
	"time"
	"unsafe"

	"golang.org/x/sys/windows"
)

func cursor() point {
	var p point
	pGetCursorPos.Call(uintptr(unsafe.Pointer(&p)))
	return p
}

func TestInputHelper(t *testing.T) {
	me, _ := os.Executable()
	other := filepath.Join(t.TempDir(), "other.exe")
	os.WriteFile(other, []byte("MZ something else"), 0600)
	pipe := inputPipe(sessionID()) + "-test"
	go serveInput(pipe, me)
	go serveInput(pipe+"2", other) // stands for a caller that is another program
	time.Sleep(300 * time.Millisecond)

	if _, err := dialInput(pipe, other); err == nil {
		t.Error("a program that poses as the helper was accepted")
	} else {
		t.Log(err)
	}
	dialInput(pipe+"2", other) // Wine hands the first caller to an instance nobody serves
	c, err := dialInput(pipe+"2", me)
	if err != nil {
		t.Fatal(err)
	}
	before := cursor()
	move := append([]byte{0, 1}, unsafe.Slice((*byte)(unsafe.Pointer(&mouseInput{dx: 77, dy: 77, flags: 1})), inputSize)...)
	c.Write(move)
	c.SetReadDeadline(time.Now().Add(3 * time.Second))
	if _, err := c.Read(make([]byte, 1)); err == nil || os.IsTimeout(err) {
		t.Error("a stranger was not turned away:", err)
	}
	if cursor() != before {
		t.Error("a stranger moved the pointer")
	}

	c, err = dialInput(pipe, me)
	if err != nil {
		t.Fatal(err)
	}
	elevated.set(c)
	a := cursor()
	(&win{}).Move(30, 20)
	time.Sleep(300 * time.Millisecond)
	if b := cursor(); b == a {
		t.Error("the pointer did not move", a, b)
	} else {
		t.Log("moved", a, b)
	}
	if !elevated.ready() {
		t.Error("the helper hung up")
	}
	long := make([]rune, 3000) // several batches
	for i := range long {
		long[i] = 'x'
	}
	(&win{}).Text(string(long))
	time.Sleep(300 * time.Millisecond)
	if !elevated.ready() {
		t.Error("long text broke the link")
	}
	// Anything but mouse and keyboard ends the link.
	bad := [inputSize]byte{0: 2}
	elevated.send(unsafe.Pointer(&bad), 1)
	c.SetReadDeadline(time.Now().Add(3 * time.Second))
	if _, err := io.ReadFull(c, make([]byte, 1)); err == nil || os.IsTimeout(err) {
		t.Error("a bad record was accepted")
	}
	c.Close()
	a = cursor()
	(&win{}).Move(15, 15) // first try finds the link closed and goes the normal way
	time.Sleep(300 * time.Millisecond)
	if b := cursor(); b == a || elevated.ready() {
		t.Error("no fallback", a, b)
	}
}

func TestInputSetting(t *testing.T) {
	sid := "S-1-5-21-1-2-3-1001"
	if inputAllowed(sid) {
		t.Error("on by default")
	}
	if err := setInputAllowed(sid, true); err != nil || !inputAllowed(sid) || inputAllowed("S-1-5-21-1-2-3-1002") {
		t.Error("not turned on for just this user", err)
	}
	if err := setInputAllowed(sid, false); err != nil || inputAllowed(sid) {
		t.Error("not turned off", err)
	}
	if setInputAllowed("nonsense", true) == nil {
		t.Error("nonsense accepted")
	}
	if n := unsafe.Sizeof(shellExecInfo{}); n != 112 {
		t.Error("shellExecInfo", n)
	}
}

func TestUIAccess(t *testing.T) {
	var self, d windows.Token
	if err := windows.OpenProcessToken(windows.CurrentProcess(), windows.TOKEN_DUPLICATE|windows.TOKEN_QUERY, &self); err != nil {
		t.Fatal(err)
	}
	if err := windows.DuplicateTokenEx(self, windows.MAXIMUM_ALLOWED, nil, windows.SecurityImpersonation, windows.TokenPrimary, &d); err != nil {
		t.Fatal(err)
	}
	t.Log("mark:", markUIAccess(d)) // needs the service's rights, and real Windows
}
