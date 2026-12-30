//go:build !windows

package main

import (
	"errors"
	"fmt"
	"strings"
	"sync"
	"testing"
	"time"
)

type padPC struct {
	platform
	mu   sync.Mutex
	log  []string
	down map[string]bool
	dev  *padDev
	fail bool
}

func (p *padPC) note(k string, d bool) {
	p.mu.Lock()
	defer p.mu.Unlock()
	p.log = append(p.log, fmt.Sprint(k, d))
	if d {
		p.down[k] = true
	} else {
		delete(p.down, k)
	}
}
func (p *padPC) Hold(k string, d bool)   { p.note(k, d) }
func (p *padPC) Button(b string, d bool) { p.note("mouse "+b, d) }
func (p *padPC) NewPad() (padDevice, error) {
	if p.fail {
		return nil, errors.New("no")
	}
	p.dev = &padDev{}
	return p.dev, nil
}
func (p *padPC) held() string {
	p.mu.Lock()
	defer p.mu.Unlock()
	var a []string
	for _, k := range strings.Fields("w a s d up down left right space ctrl shift 1") {
		if p.down[k] {
			a = append(a, k)
		}
	}
	for _, k := range []string{"mouse l", "mouse r"} {
		if p.down[k] {
			a = append(a, k)
		}
	}
	return strings.Join(a, ",")
}

type padDev struct {
	mu     sync.Mutex
	last   padState
	closed bool
}

func (d *padDev) Set(s padState) error { d.mu.Lock(); d.last = s; d.mu.Unlock(); return nil }
func (d *padDev) Close()               { d.closed = true }

func newPadPC() (*padPC, *pad) {
	p := &padPC{down: map[string]bool{}}
	return p, &pad{p: p}
}

func want(t *testing.T, p *padPC, s string) {
	t.Helper()
	if h := p.held(); h != s {
		t.Fatalf("held %q, want %q", h, s)
	}
}

func TestPadShoot(t *testing.T) {
	p, g := newPadPC()
	g.set("shoot", false, false, []int{padA | padL3, 0, 255, 0, 32767, 0, 0})
	want(t, p, "w,space,shift,mouse l")
	g.set("shoot", false, false, []int{padUp, 255, 0, -24000, -24000, 0, 0})
	want(t, p, "a,s,1,mouse r")
	g.set("shoot", false, true, []int{0, 0, 0, 32767, 2000, 0, 0})
	want(t, p, "right")
	g.set("shoot", false, true, []int{0, 0, 0, 3000, 2000, 0, 0})
	want(t, p, "")
	g.set("shoot", false, true, []int{padA, 0, 255, 0, 0, 0, 0})
	g.set("", false, false, nil)
	want(t, p, "")
	g.set("shoot", false, false, []int{padA, 0, 0, 0, 0, 0, 0}) // opens again
	want(t, p, "space")
	g.set("shoot", false, false, []int{1}) // nonsense closes
	want(t, p, "")
}

func TestPadSilence(t *testing.T) {
	p, g := newPadPC()
	g.set("drive", false, false, []int{0, 0, 255, 32767, 0, 0, 0})
	time.Sleep(200 * time.Millisecond)
	want(t, p, "w,d")
	time.Sleep(1600 * time.Millisecond)
	want(t, p, "")
	g.set("drive", false, false, []int{0, 255, 0, 0, 0, 0, 0})
	want(t, p, "s")
	g.close()
	want(t, p, "")
}

func TestPadSteer(t *testing.T) {
	for _, part := range []float64{.25, .5, .75} {
		p, g := newPadPC()
		g.set("drive", false, false, []int{0, 0, 0, int(-part * 32767), 0, 0, 0})
		on, n := 0, 0
		for end := time.Now().Add(800 * time.Millisecond); time.Now().Before(end); time.Sleep(time.Millisecond) {
			if n++; p.held() == "a" {
				on++
			}
		}
		g.close()
		if f := float64(on) / float64(n); f < part-.13 || f > part+.13 {
			t.Errorf("steering %.2f held the key %.2f of the time", part, f)
		}
		want(t, p, "")
	}
}

func TestPadController(t *testing.T) {
	p, g := newPadPC()
	if err := g.set("drive", true, false, []int{padA, 0, 255, -16000, 0, 0, 0}); err != nil {
		t.Fatal(err)
	}
	d := p.dev
	d.mu.Lock()
	if d.last != (padState{buttons: padA, rt: 255, lx: -16000}) {
		t.Fatal(d.last)
	}
	d.mu.Unlock()
	want(t, p, "") // no keys as well
	time.Sleep(1700 * time.Millisecond)
	d.mu.Lock()
	if d.last != (padState{}) {
		t.Fatal("silence", d.last)
	}
	d.mu.Unlock()
	g.close()
	if !d.closed {
		t.Fatal("left plugged in")
	}
	p.fail = true
	if g.set("shoot", true, false, []int{padA, 0, 0, 0, 0, 0, 0}) == nil {
		t.Fatal("the phone is not told")
	}
	want(t, p, "space") // falls back to the keyboard
	if g.set("shoot", true, false, []int{padA, 0, 0, 0, 0, 0, 0}) != nil {
		t.Fatal("told twice")
	}
	g.close()
	want(t, p, "")
}
