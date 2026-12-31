package main

// The PC's screen on the phone. Only over a local connection, and only while the PC is unlocked.
// The picture is cut into tiles. Only tiles that changed are sent, and the next picture is taken when the
// phone has shown the last one, so a slow link shows fewer pictures and never falls behind.
import (
	"bytes"
	"encoding/binary"
	"errors"
	"hash/maphash"
	"image"
	"image/jpeg"
	"runtime"
	"sync"
	"time"
)

const (
	tileW, tileH = 256, 128
	viewHead     = 14 // bytes before the picture: 2, last, number, width, height, x, y, 2 spare
)

var errNoView = errors.New("The screen cannot be shown now.")

type view struct {
	stop   chan struct{}
	ack    chan struct{}
	screen int
	count  int
}

type tile struct {
	hash uint64
	fine bool // sent in good quality
}

// startView shows screen n, or ends it when on is false.
func (s *server) startView(ses *session, on bool, n int) {
	if ses.view != nil {
		close(ses.view.stop)
		ses.view = nil
	}
	if !on {
		return
	}
	no := ""
	switch {
	case s.owners != nil || s.p.Locked() == 1:
		no = "Unlock the PC first."
	case ses.via == viaInternet:
		no = "The screen is shown only near the PC, over Wi-Fi, a hotspot or Bluetooth."
	case !s.p.Active():
		no = errNoView.Error()
	}
	if no != "" {
		ses.c.send(map[string]any{"t": "view", "s": no})
		return
	}
	c := max(1, s.p.Screens())
	v := &view{stop: make(chan struct{}), ack: make(chan struct{}, 1), screen: ((n % c) + c) % c, count: c}
	ses.view = v
	if !ses.viewed {
		ses.viewed = true
		go s.p.Notify(ses.d.Name + " shows this screen.")
	}
	go s.runView(ses, v)
}

func (s *server) runView(ses *session, v *view) {
	together := max(1, min(4, runtime.NumCPU()/2)) // tiles packed at the same time
	side, rough := 1920, 62
	if ses.via == "Bluetooth" {
		side, rough = 1280, 38
	}
	seed := maphash.MakeSeed()
	var tiles []tile
	var size image.Point
	bad, calm := 0, 0
	rest := func(d time.Duration) bool {
		select {
		case <-v.stop:
			return false
		case <-time.After(d):
			return true
		}
	}
	end := func(why string) { ses.c.send(map[string]any{"t": "view", "s": why}) }
	ses.c.send(map[string]any{"t": "view", "n": v.screen, "of": v.count})
	for num := uint16(0); ; {
		began := time.Now()
		if s.p.Locked() == 1 {
			end("The PC is locked.")
			return
		}
		im, err := s.p.Grab(v.screen, side)
		if err != nil { // also while Windows dims the screen to ask for permission
			if bad++; bad > 40 {
				end(errNoView.Error())
				return
			}
			if !rest(250 * time.Millisecond) {
				return
			}
			continue
		}
		bad = 0
		if im.Rect.Size() != size {
			size = im.Rect.Size()
			tiles = make([]tile, ((size.X+tileW-1)/tileW)*((size.Y+tileH-1)/tileH))
		}
		type job struct {
			r image.Rectangle
			q int
		}
		var jobs, better []job
		i := 0
		for y := 0; y < size.Y; y += tileH {
			for x := 0; x < size.X; x += tileW {
				r := image.Rect(x, y, x+tileW, y+tileH).Intersect(im.Rect)
				h := tileHash(seed, im, r)
				t := &tiles[i]
				if t.hash != h {
					*t = tile{hash: h}
					jobs = append(jobs, job{r, rough})
				} else if !t.fine && len(better) < 12 {
					better = append(better, job{r, 88})
				}
				i++
			}
		}
		if len(jobs) > 0 {
			calm = 0
		} else if calm++; calm > 3 && len(better) > 0 { // nothing moves, so there is time for sharp text
			jobs = better
			for _, j := range jobs {
				tiles[j.r.Min.Y/tileH*((size.X+tileW-1)/tileW)+j.r.Min.X/tileW].fine = true
			}
		}
		if len(jobs) > 0 {
			select { // an answer left from before
			case <-v.ack:
			default:
			}
			num++
			for k := 0; k < len(jobs); k += together {
				part := jobs[k:min(k+together, len(jobs))]
				out := make([][]byte, len(part))
				var wg sync.WaitGroup
				for i, j := range part {
					wg.Add(1)
					go func() { defer wg.Done(); out[i] = tileFrame(im, j.r, j.q, num, k+i == len(jobs)-1) }()
				}
				wg.Wait()
				for _, b := range out {
					select {
					case <-v.stop:
						return
					default:
					}
					if ses.c.sendRaw(b) != nil {
						return
					}
				}
			}
			select {
			case <-v.stop:
				return
			case <-v.ack:
			case <-time.After(15 * time.Second):
			}
		}
		if !rest(max(5*time.Millisecond, 60*time.Millisecond-time.Since(began))) {
			return
		}
	}
}

func tileHash(seed maphash.Seed, im *image.RGBA, r image.Rectangle) uint64 {
	var h maphash.Hash
	h.SetSeed(seed)
	for y := r.Min.Y; y < r.Max.Y; y++ {
		o := im.PixOffset(r.Min.X, y)
		h.Write(im.Pix[o : o+r.Dx()*4])
	}
	return h.Sum64() | 1 // never 0, which stands for not sent
}

func tileFrame(im *image.RGBA, r image.Rectangle, q int, num uint16, last bool) []byte {
	head := make([]byte, viewHead)
	head[0] = 2
	if last {
		head[1] = 1
	}
	for i, v := range []int{int(num), im.Rect.Dx(), im.Rect.Dy(), r.Min.X, r.Min.Y} {
		binary.BigEndian.PutUint16(head[2+2*i:], uint16(v))
	}
	for {
		b := bytes.NewBuffer(head)
		jpeg.Encode(b, im.SubImage(r), &jpeg.Options{Quality: q})
		if b.Len() < maxFrame-1024 || q <= 10 {
			return b.Bytes()
		}
		head, q = head[:viewHead:viewHead], q/2
	}
}

// point acts at a place on the shown screen; x and y go from 0 to 65535.
func (s *server) point(ses *session, m *msg) {
	if ses.view == nil || s.p.Locked() == 1 {
		return
	}
	s.p.PointAt(ses.view.screen, float64(max(0, min(65535, m.X)))/65535, float64(max(0, min(65535, m.Y)))/65535)
	switch m.K {
	case "tap":
		s.p.Button("l", true)
		s.p.Button("l", false)
	case "right":
		s.p.Button("r", true)
		s.p.Button("r", false)
	case "down":
		s.p.Button("l", true)
	case "up":
		s.p.Button("l", false)
	case "wheel":
		s.p.Scroll(clamp(m.val(0), 2400), clamp(m.val(1), 2400))
	}
}

func (m *msg) val(i int) int {
	if i < len(m.V) {
		return m.V[i]
	}
	return 0
}
