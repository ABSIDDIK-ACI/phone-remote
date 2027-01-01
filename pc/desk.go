package main

// What the phone can see and change on a running desktop: clipboard, volume, what is playing, open windows.
// Also waking this PC from sleep, and locking it when a phone is carried away.
import (
	"bytes"
	"encoding/json"
	"errors"
	"image"
	"log"
	"net"
	"strings"
	"time"
)

type playing struct {
	Title  string `json:"n"`
	Artist string `json:"a"`
	On     bool   `json:"on"`
}

type window struct {
	ID    int    `json:"id"`
	Title string `json:"n"`
	App   string `json:"a"`
	Small bool   `json:"min"`
}

// desk is the part of the platform behind this file.
type desk interface {
	ClipGet() (string, error)
	ClipShare() (string, error) // as ClipGet, but nothing that a password manager keeps to itself
	ClipSet(s string) error
	Volume() (percent int, muted bool, err error)
	SetVolume(percent int) error
	SetMute(on bool) error
	Battery() (percent int, plugged bool) // percent is -1 without a battery
	Playing() *playing                    // nil when nothing is
	Windows() []window                    // the front one first
	ShowWindow(id int) error
	CloseWindow(id int) error // as if its close button was pressed
	WakeReady() string        // yes, no, or empty when unknown
	Near(bt string) int       // a phone's Bluetooth answers: 1 yes, 0 no, -1 unknown
	Screens() int
	Grab(n, side int) (*image.RGBA, error)
	PointAt(n int, fx, fy float64)
	Notes(after int64) ([]pcNote, int64, error)
}

const clipMax = 60000 // bytes as sent; has to fit in one message

var errClipBig = errors.New("The copied text is too long. Send it as a file.")

func short(s string, n int) string {
	if r := []rune(s); len(r) > n {
		return string(r[:n-1]) + "…"
	}
	return s
}

// desk answers the phone. It runs on its own, because Windows can take a moment.
func (s *server) desk(ses *session, m *msg) {
	fail := func(err error) {
		if err != nil {
			ses.c.send(map[string]any{"t": "err", "s": err.Error()})
		}
	}
	if s.owners != nil {
		return
	}
	if s.p.Locked() == 1 { // the lock screen keeps all of this to itself
		if m.T == "info" {
			ses.c.send(map[string]any{"t": "info", "locked": true})
		} else {
			fail(errors.New("Unlock the PC first."))
		}
		return
	}
	switch m.T {
	case "clip":
		if err := s.p.ClipSet(m.S); err != nil {
			fail(err)
			return
		}
		ses.c.send(map[string]any{"t": "note", "s": "Copied to the PC. Paste it there."})
	case "clipget":
		t, err := s.p.ClipGet()
		if err == nil && t == "" {
			err = errors.New("There is no copied text on the PC.")
		}
		var b bytes.Buffer
		if err == nil {
			e := json.NewEncoder(&b)
			e.SetEscapeHTML(false) // or copied web code would grow a lot
			e.Encode(map[string]any{"t": "clip", "s": t})
			if b.Len() > clipMax {
				err = errClipBig
			}
		}
		if err != nil {
			fail(err)
			return
		}
		ses.c.sendRaw(b.Bytes())
	case "vol":
		fail(s.p.SetVolume(max(0, min(100, m.X))))
	case "mute":
		fail(s.p.SetMute(m.O))
	case "win":
		if m.K == "close" {
			fail(s.p.CloseWindow(m.X))
		} else {
			fail(s.p.ShowWindow(m.X))
		}
	case "info":
		o := map[string]any{"t": "info"}
		if v, q, err := s.p.Volume(); err == nil {
			o["vol"], o["mute"] = v, q
		}
		if v, on := s.p.Battery(); v >= 0 {
			o["bat"], o["ac"] = v, on
		}
		if p := s.p.Playing(); p != nil {
			o["play"] = playing{short(p.Title, 120), short(p.Artist, 80), p.On}
		}
		l := s.p.Windows()
		if len(l) > 40 {
			l = l[:40]
		}
		out := []window{}
		for _, w := range l {
			w.Title, w.App = short(w.Title, 100), short(w.App, 40)
			out = append(out, w)
		}
		o["wins"] = out
		ses.c.send(o)
	}
}

// macs lists the network adapters a wake-up message can be sent to.
func macs() []string {
	l, _ := net.Interfaces()
	out := []string{}
	for _, i := range l {
		n := strings.ToLower(i.Name)
		if len(i.HardwareAddr) != 6 || i.Flags&net.FlagLoopback != 0 || i.Flags&net.FlagUp == 0 || strings.Contains(n, "bluetooth") || strings.Contains(n, "vethernet") || strings.Contains(n, "vmware") || strings.Contains(n, "virtualbox") {
			continue
		}
		if a := i.HardwareAddr.String(); a != "00:00:00:00:00:00" && len(out) < 6 {
			out = append(out, a)
		}
	}
	return out
}

// ---- lock when a phone is carried away ----

const awayMisses = 3 // checks in a row without an answer

var awayEvery = 20 * time.Second

type awayState struct {
	seen bool // the phone was here since the PC was last locked
	miss int
}

func (s *server) setAway(id string, on bool) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	d := s.find(id)
	if d == nil {
		return errors.New("That phone is gone.")
	}
	if on && d.BT == "" {
		return errors.New("Connect this phone once over Bluetooth first. In the phone app, open Settings and set Connect using to Bluetooth only, then change it back.")
	}
	d.Away, d.away = on, awayState{}
	return s.save()
}

func (s *server) watchAway() {
	for {
		time.Sleep(awayEvery)
		if s.p.Active() && s.awayStep() {
			log.Println("locked, because the phone is out of Bluetooth range")
			if err := s.p.Lock(); err != nil {
				log.Println("lock:", err)
			}
		}
	}
}

// awayStep looks for the phones once and tells if it is time to lock. A PC is never locked by a phone
// that was not seen first, by an unknown answer, or while another of these phones is still here.
func (s *server) awayStep() bool {
	type one struct {
		d    *device
		bt   string
		link string
	}
	s.mu.Lock()
	var l []one
	for _, d := range s.cfg.Devices {
		if d.Away && d.BT != "" {
			o := one{d: d, bt: d.BT}
			if d.session != nil && !(d.session.rest && d.session.via != "Bluetooth") {
				o.link = d.session.via
			}
			l = append(l, o)
		}
	}
	s.mu.Unlock()
	if len(l) == 0 {
		return false
	}
	open := s.p.Locked() == 0
	lock, here := false, false
	for _, o := range l {
		r := -1
		if o.link == "Bluetooth" {
			r = 1
		} else if o.link != "" && o.link != viaInternet {
			here = true // in use on the same network, so nobody walked away
		} else if open {
			r = s.p.Near(o.bt)
		}
		s.mu.Lock()
		a := &o.d.away
		switch {
		case !open:
			*a = awayState{}
		case r == 1:
			*a = awayState{seen: true}
			here = true
		case r == 0 && a.seen:
			if a.miss++; a.miss >= awayMisses {
				lock = true
			} else {
				here = true // not sure yet
			}
		default:
			a.miss = 0
			here = here || a.seen
		}
		s.mu.Unlock()
	}
	if !lock || here || s.p.Locked() != 0 {
		return false
	}
	s.mu.Lock()
	for _, o := range l {
		o.d.away = awayState{}
	}
	s.mu.Unlock()
	return true
}
