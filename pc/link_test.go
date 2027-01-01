//go:build !windows

package main

import (
	"bytes"
	"fmt"
	"image"
	"net"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"
)

// deskPC is a PC with its own pointer, clipboard and folders.
type deskPC struct {
	fake
	mu   sync.Mutex
	log  []string
	text string
	pos  image.Point
	dir  string
	lock bool
}

func (p *deskPC) add(f string, a ...any) {
	p.mu.Lock()
	p.log = append(p.log, fmt.Sprintf(f, a...))
	p.mu.Unlock()
}
func (p *deskPC) has(s string) bool {
	p.mu.Lock()
	defer p.mu.Unlock()
	return strings.Contains(strings.Join(p.log, "\n")+"\n", s+"\n")
}
func (p *deskPC) Cursor() image.Point { p.mu.Lock(); defer p.mu.Unlock(); return p.pos }
func (p *deskPC) Place(x, y int)      { p.mu.Lock(); p.pos = image.Pt(x, y); p.mu.Unlock(); p.add("place") }
func (p *deskPC) Move(x, y int) {
	p.mu.Lock()
	p.pos, _, _ = step(p.Monitors(), p.pos, x, y)
	p.mu.Unlock()
}
func (p *deskPC) RawKey(vk, sc int, e, d bool) { p.add("key %d %d %v %v", vk, sc, e, d) }
func (p *deskPC) Button(b string, d bool)      { p.add("button %s %v", b, d) }
func (p *deskPC) Scroll(x, y int)              { p.add("scroll %d %d", x, y) }
func (p *deskPC) Text(s string)                { p.add("text %s", s) }
func (p *deskPC) ClipGet() (string, error)     { p.mu.Lock(); defer p.mu.Unlock(); return p.text, nil }
func (p *deskPC) ClipShare() (string, error)   { return p.ClipGet() }
func (p *deskPC) ClipSet(s string) error       { p.mu.Lock(); defer p.mu.Unlock(); p.text = s; return nil }
func (p *deskPC) Locked() int {
	p.mu.Lock()
	defer p.mu.Unlock()
	if p.lock {
		return 1
	}
	return 0
}
func (p *deskPC) setLock(on bool)  { p.mu.Lock(); p.lock = on; p.mu.Unlock() }
func (p *deskPC) Places() []fentry { return []fentry{{Name: "Documents", Dir: true, Path: p.dir}} }
func (p *deskPC) SaveDir() string  { return filepath.Join(p.dir, "got") }

func wait(t *testing.T, what string, f func() bool) {
	t.Helper()
	for i := 0; i < 250; i++ {
		if f() {
			return
		}
		time.Sleep(20 * time.Millisecond)
	}
	t.Fatal("never: " + what)
}

func newPC(t *testing.T, name string, port int) (*server, *deskPC) {
	p := &deskPC{pos: image.Pt(800, 450), dir: t.TempDir()}
	s, err := newServer(p, t.TempDir(), port)
	if err != nil {
		t.Fatal(err)
	}
	s.name = name
	return s, p
}

func TestDesk(t *testing.T) {
	port := freePort(t)
	a, pa := newPC(t, "Left", port)
	b, pb := newPC(t, "Right", port)
	go b.listen()
	go a.linkLoop()
	time.Sleep(300 * time.Millisecond)
	code, _ := b.newCode()
	if _, err := a.addPC("AAAAA-AAAAA-AAAAA-AAAAA", "127.0.0.1", "r"); err == nil {
		t.Fatal("a wrong code was accepted")
	}
	if _, err := a.addPC(code, "8.8.8.8", "r"); err == nil || !strings.Contains(err.Error(), "same network") {
		t.Fatal("an internet address was used:", err)
	}
	pa.text = "from A"
	if n, err := a.addPC(strings.ToLower(code[:5]+"-"+code[5:]), "127.0.0.1", "r"); err != nil || n != "Right" {
		t.Fatal(n, err)
	}
	if _, err := a.addPC(code, "127.0.0.1", "r"); err == nil {
		t.Fatal("the code worked twice")
	}
	id := a.cfg.Devices[0].ID
	wait(t, "link", func() bool { return (*a.cross.sides.Load())["r"] != nil })
	// The key A holds for B must not let B into A.
	var raw [16]byte
	for i := range raw {
		fmt.Sscanf(id[2*i:2*i+2], "%02x", &raw[i])
	}
	if a.lookup("Wi-Fi", modeDevice, raw) != nil {
		t.Fatal("the controlled PC could come in")
	}
	if b.lookup("Wi-Fi", modeDevice, raw) == nil || b.lookup(viaInternet, modeDevice, raw) != nil {
		t.Fatal("B must know A, and only nearby")
	}
	if r := b.signinRecord(); len(r.Devices) != 0 {
		t.Fatal("a PC was handed to the sign-in service")
	}

	c := &a.cross
	if c.mouseMove(50, 0) || c.key(0x41, 30, false, true) || c.key(0x41, 30, false, false) {
		t.Fatal("taken too early")
	}
	pa.Place(1599, 300)
	c.mouseButton("l", true)
	if c.mouseMove(5, 0) {
		t.Fatal("crossed while dragging")
	}
	c.mouseButton("l", false)
	c.key(0xA0, 42, false, true) // held here, so it also ends here
	if !c.mouseMove(5, 0) {
		t.Fatal("did not cross")
	}
	if c.key(0xA0, 42, false, false) {
		t.Fatal("Shift stays down on this PC")
	}
	wait(t, "pointer on B", func() bool { return pb.Cursor() == image.Pt(1, 300) })
	wait(t, "copied text", func() bool { s, _ := pb.ClipGet(); return s == "from A" })
	for i := 0; i < 10; i++ {
		c.mouseMove(20, 3)
	}
	wait(t, "moves", func() bool { return pb.Cursor() == image.Pt(201, 330) })
	c.key(0x25, 75, true, true)
	c.mouseButton("r", true)
	c.mouseButton("r", false)
	c.mouseWheel(0, -120)
	wait(t, "input", func() bool {
		return pb.has("key 37 75 true true") && pb.has("button r true") && pb.has("button r false") && pb.has("scroll 0 -120")
	})
	pb.ClipSet("from B")
	c.mouseMove(-400, 0)
	wait(t, "back home", func() bool { return c.away() == nil })
	if p := pa.Cursor(); p.X != 1598 || p.Y < 328 || p.Y > 332 {
		t.Fatal("came back at", p)
	}
	wait(t, "key let go", func() bool { return pb.has("key 37 75 true false") })
	wait(t, "text from B", func() bool { s, _ := pa.ClipGet(); return s == "from B" })

	// a phone on A reaches B, by moving and by name
	ph := &session{d: &device{}, c: &secureConn{rw: nopConn{}, enc: gcm(make([]byte, 32))}}
	pa.Place(1599, 100)
	a.handle(ph, &msg{T: "mv", X: 9})
	wait(t, "phone on B", func() bool { return pb.Cursor() == image.Pt(1, 100) })
	a.handle(ph, &msg{T: "tx", S: "hello"})
	a.handle(ph, &msg{T: "cl", B: "l"})
	wait(t, "phone typing", func() bool { return pb.has("text hello") && pb.has("button l false") })
	if pa.has("text hello") {
		t.Fatal("typed on both")
	}
	a.handle(ph, &msg{T: "hop"})
	if c.away() != nil {
		t.Fatal("still away")
	}
	a.handle(ph, &msg{T: "hop", S: id})
	wait(t, "hop", func() bool { return c.away() != nil })
	// Ctrl+Alt+Backspace
	c.key(0xA2, 29, false, true)
	c.key(0xA4, 56, false, true)
	if !c.key(0x08, 14, false, true) {
		t.Fatal("Backspace got through")
	}
	wait(t, "shortcut", func() bool {
		return c.away() == nil && pb.has("key 162 29 false false") && pb.has("key 164 56 false false")
	})

	// files, both ways
	big := bytes.Repeat([]byte("0123456789"), 400000)
	os.WriteFile(filepath.Join(pb.dir, "b.bin"), big, 0600)
	os.WriteFile(filepath.Join(pa.dir, "a.txt"), []byte("aa"), 0600)
	wait(t, "files on", func() bool { _, err := a.side(id); _, err2 := b.side(id); return err == nil && err2 == nil })
	if v, err := a.phoneFolder(id, pb.dir, ""); err != nil || !strings.Contains(fmt.Sprint(v), "b.bin") {
		t.Fatal(v, err)
	}
	a.copyFromPhone(id, pb.dir, []string{"b.bin"})
	wait(t, "copied to A", func() bool { g, _ := os.ReadFile(filepath.Join(pa.dir, "got", "b.bin")); return bytes.Equal(g, big) })
	if err := a.sendPath(id, filepath.Join(pa.dir, "a.txt")); err != nil {
		t.Fatal(err)
	}
	if err := a.sendPath(id, filepath.Join(pa.dir, "a.txt")); err != nil {
		t.Fatal(err)
	}
	for _, n := range []string{"a.txt", "a (2).txt"} {
		if g, _ := os.ReadFile(filepath.Join(pb.dir, "got", n)); string(g) != "aa" {
			t.Fatal("not on B:", n)
		}
	}
	b.copyFromPhone(id, pa.dir, []string{"a.txt"})
	wait(t, "B copies", func() bool { g, _ := os.ReadFile(filepath.Join(pb.dir, "got", "a (3).txt")); return string(g) == "aa" })

	// the screen
	ses, err := a.pcSession(id)
	if err != nil {
		t.Fatal(err)
	}
	v := a.watch(ses, 1)
	got := 0
	for f := range v.frames {
		if f[0] == 2 && f[1] == 1 {
			if got++; got == 2 {
				break
			}
			a.screenInput(ses, `[{"t":"viewed"},{"t":"at","x":32768,"y":32768,"k":""},{"t":"kd","x":65,"ok":true},{"t":"pow","s":"off"}]`)
		}
	}
	a.unwatch(ses, v)
	wait(t, "typing in the screen", func() bool { return pb.has("key 65 0 false true") })

	// locking B brings the mouse home, and closes the door
	a.handle(ph, &msg{T: "hop", S: id})
	pb.setLock(true)
	wait(t, "home after lock", func() bool { return c.away() == nil && len(*a.cross.sides.Load()) == 0 })
	if a.cross.hop(id) == nil {
		t.Fatal("entered a locked PC")
	}
	if _, err := a.phoneFolder(id, pb.dir, ""); err == nil {
		t.Fatal("files of a locked PC")
	}
	pb.setLock(false)
	wait(t, "open again", func() bool { return len(*a.cross.sides.Load()) == 1 })
	// losing the link lets go of every key
	a.cross.hop(id)
	c.key(0x42, 48, false, true)
	wait(t, "B down", func() bool { return pb.has("key 66 48 false true") })
	b.mu.Lock()
	b.find(id).session.c.rw.Close()
	b.mu.Unlock()
	wait(t, "lost link", func() bool { return c.away() == nil && pb.has("key 66 48 false false") })
	if b.cross.guest.Load() != 0 {
		wait(t, "guest gone", func() bool { return b.cross.guest.Load() == 0 })
	}
	wait(t, "joined again", func() bool { return len(*a.cross.sides.Load()) == 1 })
	b.remove(id)
	wait(t, "told why", func() bool {
		a.mu.Lock()
		defer a.mu.Unlock()
		return strings.Contains(a.cfg.Devices[0].trouble, "add it again")
	})
}

type nopConn struct{}

func (nopConn) Read([]byte) (int, error)    { return 0, nil }
func (nopConn) Write(b []byte) (int, error) { return len(b), nil }
func (nopConn) Close() error                { return nil }

func TestStep(t *testing.T) {
	ms := []image.Rectangle{image.Rect(0, 0, 1920, 1080), image.Rect(1920, 200, 3200, 1224)}
	for _, x := range []struct {
		at     image.Point
		dx, dy int
		to     image.Point
		side   string
	}{
		{image.Pt(1910, 500), 20, 0, image.Pt(1930, 500), ""},
		{image.Pt(1919, 100), 5, 0, image.Pt(1919, 100), ""}, // the other screen is further that way
		{image.Pt(0, 500), -3, 1, image.Pt(0, 501), "l"},
		{image.Pt(3199, 300), 4, 0, image.Pt(3199, 300), "r"},
		{image.Pt(1919, 0), 9, -9, image.Pt(1919, 0), ""}, // a corner
		{image.Pt(50, 0), 3, -2, image.Pt(53, 0), "t"},
		{image.Pt(2000, 1223), 0, 2, image.Pt(2000, 1223), "b"},
	} {
		if to, side, _ := step(ms, x.at, x.dx, x.dy); to != x.to || side != x.side {
			t.Errorf("%v: %v %q", x, to, side)
		}
	}
	if p := enterAt(ms, "r", 0); p != image.Pt(3198, 200) {
		t.Error(p)
	}
	if p := enterAt(ms, "l", 65535); p != image.Pt(1, 1079) {
		t.Error(p)
	}
}

func TestSeek(t *testing.T) {
	port := freePort(t)
	s, _ := newPC(t, "x", port)
	go s.listen()
	time.Sleep(300 * time.Millisecond)
	code, _ := s.newCode()
	tag := codeTag(code)
	if a := seek("PRMQ2"+tag, "PRMR2"+tag, port, 2*time.Second); a == "" {
		t.Error("not found by its code")
	}
	if a := seek("PRMQ2"+codeTag("X"), "PRMR2"+codeTag("X"), port, 500*time.Millisecond); a != "" {
		t.Error("found by another code")
	}
}

func freePort(t *testing.T) int {
	l, err := net.Listen("tcp4", ":0")
	if err != nil {
		t.Fatal(err)
	}
	defer l.Close()
	return l.Addr().(*net.TCPAddr).Port
}

func TestLockScreenTouch(t *testing.T) {
	s, p := newPC(t, "x", freePort(t))
	ses := func(via string, pc bool) *session {
		x := &session{d: &device{PC: pc}, via: via, c: &secureConn{rw: nopConn{}, enc: gcm(make([]byte, 32))}}
		if pc {
			x.guest = &guest{s: s, keys: map[int][3]int{}, buttons: map[string]bool{}}
		}
		return x
	}
	for _, locked := range []bool{false, true} {
		p.setLock(locked)
		for _, x := range []struct {
			ses *session
			ok  bool
		}{{ses("Wi-Fi", false), true}, {ses("Bluetooth", false), true}, {ses(viaInternet, false), !locked}, {ses("Wi-Fi", true), !locked}} {
			p.mu.Lock()
			p.log = nil
			p.mu.Unlock()
			s.handle(x.ses, &msg{T: "tx", S: "1234"})
			if p.has("text 1234") != x.ok {
				t.Error(locked, x.ses.via, x.ses.guest != nil)
			}
		}
	}
}
