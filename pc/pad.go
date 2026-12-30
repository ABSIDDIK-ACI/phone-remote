package main

import (
	"log"
	"sync"
	"time"
)

// Game pad. The phone sends the whole state of its sticks and buttons ("gp"), so a lost
// message never leaves a button stuck. Games see either a real Xbox 360 controller, when the
// ViGEmBus driver is installed, or the keyboard and mouse. Aiming with the phone's gyroscope
// arrives as ordinary mouse movement in keyboard mode, and on the right stick otherwise.
//
//	{"t":"gp","s":"shoot"|"drive"|"" (closed),"k":"x"|"k","b":"wasd"|"arrows","v":[buttons,lt,rt,lx,ly,rx,ry]}
//
// Buttons are those of an Xbox controller, with its numbers.
type padState struct {
	buttons        uint16
	lt, rt         uint8
	lx, ly, rx, ry int16
}

const (
	padUp, padDown, padLeft, padRight = 1, 2, 4, 8
	padStart, padBack, padL3, padR3   = 0x10, 0x20, 0x40, 0x80
	padLB, padRB, padGuide            = 0x100, 0x200, 0x400
	padA, padB, padX, padY            = 0x1000, 0x2000, 0x4000, 0x8000
	padAll                            = 0xF7FF
)

// padDevice is a controller as Windows sees it.
type padDevice interface {
	Set(padState) error
	Close()
}

var padKeys = map[string]map[uint16]string{
	"shoot": {padA: "space", padB: "ctrl", padX: "r", padY: "e", padLB: "q", padRB: "g", padL3: "shift", padR3: "v", padStart: "esc", padBack: "tab", padUp: "1", padRight: "2", padDown: "3", padLeft: "4"},
	"drive": {padA: "space", padB: "e", padX: "q", padY: "c", padLB: "shift", padRB: "h", padStart: "esc", padBack: "r", padUp: "up", padDown: "down", padLeft: "left", padRight: "right"},
}

const (
	padSilence = 1500 * time.Millisecond // the phone repeats its state more often than this
	steerBeat  = 80 * time.Millisecond   // a steering key is held for a part of each beat
)

type pad struct {
	p      platform
	mu     sync.Mutex
	game   string
	arrows bool
	st     padState
	seen   time.Time
	dev    padDevice
	held   map[string]bool
	stop   chan struct{}
	noXbox bool // the driver refused once; not tried again until the page is opened again
}

// set takes the newest state. The error is for the phone, and comes once.
func (g *pad) set(game string, xbox, arrows bool, v []int) error {
	if len(v) < 7 {
		game = ""
	}
	if game != "shoot" && game != "drive" {
		g.close()
		return nil
	}
	g.mu.Lock()
	defer g.mu.Unlock()
	if g.stop == nil {
		g.held, g.noXbox, g.stop = map[string]bool{}, false, make(chan struct{})
		go g.run(g.stop)
	}
	if g.game != game || g.arrows != arrows {
		g.release()
	}
	g.game, g.arrows, g.seen = game, arrows, time.Now()
	axis := func(i int) int16 { return int16(clamp(v[i], 32767)) }
	g.st = padState{uint16(v[0]) & padAll, uint8(max(0, min(255, v[1]))), uint8(max(0, min(255, v[2]))), axis(3), axis(4), axis(5), axis(6)}
	var err error
	if xbox && g.dev == nil && !g.noXbox {
		if g.dev, err = g.p.NewPad(); err != nil {
			log.Println("game controller:", err)
			g.dev, g.noXbox = nil, true
		} else {
			g.release()
		}
	} else if !xbox && g.dev != nil {
		g.dev.Close()
		g.dev = nil
	}
	g.apply(time.Now())
	return err
}

// apply hands the state to Windows. The caller holds the lock.
func (g *pad) apply(now time.Time) {
	if g.dev != nil {
		if err := g.dev.Set(g.st); err != nil {
			log.Println("game controller:", err)
			g.dev.Close()
			g.dev, g.noXbox = nil, true
		}
		return
	}
	want := map[string]bool{}
	for b, k := range padKeys[g.game] {
		if g.st.buttons&b != 0 {
			want[k] = true
		}
	}
	x, y := float64(g.st.lx)/32767, float64(g.st.ly)/32767
	up, down, left, right := "w", "s", "a", "d"
	if g.arrows {
		up, down, left, right = "up", "down", "left", "right"
	}
	if g.game == "shoot" {
		if x*x+y*y > 0.09 { // eight directions
			want[right], want[left] = x > 0.3, x < -0.3
			want[up], want[down] = y > 0.3, y < -0.3
		}
		want["mouse r"], want["mouse l"] = g.st.lt > 60, g.st.rt > 60
	} else {
		want[up], want[down] = want[up] || g.st.rt > 25, want[down] || g.st.lt > 25
		// A key is only on or off, so for a gentle turn it is tapped: the longer the tap, the sharper the turn.
		a := max(x, -x)
		part := float64(now.UnixNano()%int64(steerBeat)) / float64(steerBeat)
		if a > 0.95 || a > 0.06 && part < a {
			if x > 0 {
				want[right] = true
			} else {
				want[left] = true
			}
		}
	}
	g.hold(want)
}

func (g *pad) hold(want map[string]bool) {
	for k := range g.held {
		if !want[k] {
			delete(g.held, k)
			g.press(k, false)
		}
	}
	for k, on := range want {
		if on && !g.held[k] {
			g.held[k] = true
			g.press(k, true)
		}
	}
}

func (g *pad) press(k string, down bool) {
	switch k {
	case "mouse l":
		g.p.Button("l", down)
	case "mouse r":
		g.p.Button("r", down)
	default:
		g.p.Hold(k, down)
	}
}

// release lets go of everything.
func (g *pad) release() {
	g.hold(nil)
	if g.dev != nil {
		g.dev.Set(padState{})
	}
}

// run taps the steering keys, and lets go of everything when the phone falls silent.
func (g *pad) run(stop chan struct{}) {
	t := time.NewTicker(8 * time.Millisecond)
	defer t.Stop()
	for {
		select {
		case <-stop:
			return
		case <-t.C:
		}
		g.mu.Lock()
		if g.stop == stop {
			now := time.Now()
			if now.Sub(g.seen) > padSilence {
				if g.st != (padState{}) {
					g.st = padState{}
					g.release()
				}
			} else if g.dev == nil && g.game == "drive" {
				g.apply(now)
			}
		}
		g.mu.Unlock()
	}
}

func (g *pad) close() {
	g.mu.Lock()
	defer g.mu.Unlock()
	if g.stop == nil {
		return
	}
	close(g.stop)
	g.stop = nil
	g.st = padState{}
	g.release()
	if g.dev != nil {
		g.dev.Close()
		g.dev = nil
	}
	g.game = ""
}
