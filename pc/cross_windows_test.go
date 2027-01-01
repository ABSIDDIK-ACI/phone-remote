package main

import (
	"image"
	"testing"
	"time"
)

func TestPlace(t *testing.T) {
	w := &win{}
	ms := w.Monitors()
	if len(ms) == 0 {
		t.Skip("no screen")
	}
	for _, p := range []image.Point{{X: 100, Y: 120}, {X: ms[0].Max.X - 2, Y: 7}, {X: 1, Y: ms[0].Max.Y - 1}, {X: 601, Y: 333}} {
		w.Place(p.X, p.Y)
		time.Sleep(80 * time.Millisecond)
		if at := w.Cursor(); at != p {
			t.Error("wanted", p, "got", at)
		}
	}
	w.PointAt(0, .5, .5)
	time.Sleep(80 * time.Millisecond)
	if at := w.Cursor(); at.Sub(ms[0].Max.Div(2)) != (image.Point{}) && at.Sub(ms[0].Max.Div(2)) != image.Pt(0, 0) {
		t.Log("middle", at)
	}
}

// Watching can be switched on and off again and again without harm.
func TestWatch(t *testing.T) {
	w := &win{}
	s := &server{p: w}
	s.cross.init(s)
	w.hooks.c = &s.cross
	for i := 0; i < 20; i++ {
		w.Watch(true)
		w.Watch(true)
		w.Watch(false)
	}
	w.Watch(true)
	w.Place(50, 50)
	w.RawKey(0x10, 0, false, true)
	w.RawKey(0x10, 0, false, false)
	time.Sleep(200 * time.Millisecond)
	if len(s.cross.local) != 0 {
		t.Error("counted its own keys")
	}
	w.Watch(false)
}
