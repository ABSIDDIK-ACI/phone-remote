//go:build !windows

package main

// Stand-in used only to test the protocol on a development machine. It types and unlocks nothing.
import (
	"encoding/json"
	"errors"
	"fmt"
	"image"
	"image/color"
	"image/draw"
	"io/fs"
	"log"
	"os"
	"strconv"
	"strings"
	"sync/atomic"
	"time"
)

type fake struct {
	locked atomic.Int32
	admin  atomic.Bool
	lockIn atomic.Bool
	vol    atomic.Int32
	quiet  atomic.Bool
	shut   atomic.Bool
	near   func(string) int
	notes  string
	at     atomic.Pointer[image.Point]
	cur    atomic.Pointer[image.Point]
}

func say(f string, a ...any) { fmt.Printf("ACT "+f+"\n", a...) }
func (f *fake) Move(x, y int) {
	p, _, _ := step(f.Monitors(), f.Cursor(), x, y)
	f.cur.Store(&p)
	say("move %d %d", x, y)
}
func (f *fake) Button(b string, d bool) { say("button %s %v", b, d) }
func (f *fake) Scroll(x, y int)         { say("scroll %d %d", x, y) }
func (f *fake) Laser(on bool)           { say("laser %v", on) }
func (f *fake) Text(s string)           { say("text %s", s) }
func (f *fake) Key(k string, m []string) error {
	if k == "bogus" {
		return errors.New("Unknown key: " + k)
	}
	say("key %s %v", k, m)
	return nil
}
func (f *fake) Open(q string) (string, error) { say("open %s", q); return q, nil }
func (f *fake) Lock() error                   { say("lock"); f.locked.Store(1); return nil }
func (f *fake) Power(a string) error          { say("power %s", a); return nil }
func (f *fake) Locked() int {
	if p := os.Getenv("PR_OPEN"); p != "" {
		if _, err := os.Stat(p); err == nil { // a test wants it unlocked
			return 0
		}
	}
	return int(f.locked.Load())
}
func (f *fake) Active() bool {
	_, err := os.Stat("/tmp/pr_inactive_" + os.Getenv("PR_USER"))
	return err != nil
}
func (f *fake) UnlockReady() bool { return true }
func (f *fake) AskPassword() (string, []byte, error) {
	return `PC\tester`, []byte("s3cret পাস"), nil
}
func (f *fake) Unlock(u string, p []byte, w func()) error {
	if string(p) != "s3cret পাস" {
		return errors.New("wrong password")
	}
	say("unlock %s", u)
	f.locked.Store(0)
	return nil
}
func (f *fake) Protect(b []byte) ([]byte, error)   { return append([]byte{}, b...), nil }
func (f *fake) Unprotect(b []byte) ([]byte, error) { return append([]byte{}, b...), nil }
func (f *fake) Discoverable(time.Duration)         {}
func (f *fake) Places() []fentry {
	return []fentry{{Name: "Documents", Dir: true, Path: os.Getenv("PR_ROOT")}}
}
func (f *fake) SaveDir() string               { return os.Getenv("PR_SAVE") }
func (s *server) openSaved() error            { say("open received"); return nil }
func hiddenFile(n string, _ fs.FileInfo) bool { return strings.HasPrefix(n, ".") }
func (f *fake) Notify(t string)               { say("notify %s", t) }
func (f *fake) RunSetup(p string) error       { say("setup %s", p); return nil }
func openLocked(p string) (*os.File, error)   { return os.Open(p) }
func (f *fake) Launch(t string) error         { say("launch %s", t); return nil }
func (f *fake) OpenPage()                     { say("page") }
func (f *fake) Hold(k string, d bool)         { say("hold %s %v", k, d) }
func (f *fake) PadDriver() bool               { return os.Getenv("PR_VIGEM") != "" }
func (f *fake) NewPad() (padDevice, error) {
	if os.Getenv("PR_VIGEM") != "ok" {
		return nil, errors.New("The Xbox controller could not start.")
	}
	say("controller in")
	return fakePad{}, nil
}

type fakePad struct{}

func (fakePad) Set(s padState) error { say("controller %v", s); return nil }
func (fakePad) Close()               { say("controller out") }
func (f *fake) AdminWindows() string {
	if f.admin.Load() {
		return "on"
	}
	return "off"
}
func (f *fake) SetAdminWindows(on bool) error {
	if os.Getenv("PR_DECLINE") != "" {
		return errors.New("Nothing was changed, because an administrator did not approve it.")
	}
	f.admin.Store(on)
	return nil
}
func (f *fake) LockInput() string {
	if f.lockIn.Load() {
		return "on"
	}
	return "off"
}
func (f *fake) SetLockInput(on bool) error {
	if os.Getenv("PR_DECLINE") != "" {
		return errors.New("Nothing was changed, because an administrator did not approve it.")
	}
	f.lockIn.Store(on)
	return nil
}
func (f *fake) BluetoothAddr() string { return "" }

var fakeClip atomic.Value

func (f *fake) ClipGet() (string, error) { s, _ := fakeClip.Load().(string); return s, nil }
func (f *fake) ClipSet(s string) error {
	fakeClip.Store(s)
	say("clip %s", strings.ReplaceAll(short(s, 60), "\n", "|"))
	return nil
}
func (f *fake) ClipShare() (string, error) { return f.ClipGet() }
func (f *fake) Monitors() []image.Rectangle {
	return []image.Rectangle{image.Rect(0, 0, 1600, 900)}
}
func (f *fake) Cursor() image.Point {
	if p := f.cur.Load(); p != nil {
		return *p
	}
	return image.Pt(800, 450)
}
func (f *fake) Place(x, y int) { say("place %d %d", x, y); f.cur.Store(&image.Point{X: x, Y: y}) }
func (f *fake) RawKey(vk, sc int, ext, d bool) {
	say("raw %d %d %v %v", vk, sc, ext, d)
}
func (f *fake) Watch(on bool)              { say("watch %v", on) }
func (f *fake) Volume() (int, bool, error) { return int(f.vol.Load()), f.quiet.Load(), nil }
func (f *fake) SetVolume(n int) error      { say("volume %d", n); f.vol.Store(int32(n)); return nil }
func (f *fake) SetMute(on bool) error      { say("mute %v", on); f.quiet.Store(on); return nil }
func (f *fake) Battery() (int, bool)       { return 64, true }
func (f *fake) Playing() *playing {
	return &playing{"আমার সোনার বাংলা", "Artist", true}
}
func (f *fake) Windows() []window {
	l := []window{{ID: 7, Title: "Report.xlsx - Excel", App: "EXCEL"}}
	if !f.shut.Load() {
		l = append(l, window{ID: 9, Title: "Notes", App: "notepad", Small: true})
	}
	return l
}
func (f *fake) ShowWindow(id int) error {
	if id != 7 && id != 9 {
		return errors.New("That window is already closed.")
	}
	say("show %d", id)
	return nil
}
func (f *fake) CloseWindow(id int) error { say("close %d", id); f.shut.Store(id == 9); return nil }
func (f *fake) WakeReady() string        { return "no" }
func (f *fake) Near(bt string) int {
	if f.near != nil {
		return f.near(bt)
	}
	return -1
}

func (f *fake) Screens() int { return 2 }
func (f *fake) Grab(n, side int) (*image.RGBA, error) {
	im := image.NewRGBA(image.Rect(0, 0, min(side, 1600), min(side, 1600)*9/16))
	for y := 0; y < im.Rect.Dy(); y++ {
		for x := 0; x < im.Rect.Dx(); x++ {
			im.SetRGBA(x, y, color.RGBA{uint8(x / 8), uint8(y / 4), uint8(90 * n), 255})
		}
	}
	if p := f.at.Load(); p != nil { // a square where the pointer is
		draw.Draw(im, image.Rect(p.X-20, p.Y-20, p.X+20, p.Y+20), image.White, image.Point{}, draw.Src)
	}
	return im, nil
}
func (f *fake) PointAt(n int, x, y float64) {
	say("at %d %.3f %.3f", n, x, y)
	f.at.Store(&image.Point{X: int(x * 1600), Y: int(y * 900)})
}

// Notes reads "number|app|title|text" lines from a file; they count as new.
func (f *fake) Notes(after int64) (out []pcNote, last int64, err error) {
	p := os.Getenv("PR_NOTES")
	if p == "" {
		p = f.notes
	}
	b, err := os.ReadFile(p)
	if err != nil {
		return nil, 0, err
	}
	for _, l := range strings.Split(strings.TrimSpace(string(b)), "\n") {
		if v := strings.SplitN(l, "|", 4); len(v) == 4 {
			n, _ := strconv.ParseInt(v[0], 10, 64)
			if last = max(last, n); after >= 0 && n > after {
				out = append(out, pcNote{n, time.Now(), v[1], v[2], v[3]})
			}
		}
	}
	return
}

func main() {
	port, _ := strconv.Atoi(os.Getenv("PR_PORT"))
	if n, err := strconv.Atoi(os.Getenv("PR_LIMIT")); err == nil {
		quickLimit = time.Duration(n) * time.Second
	}
	if port == 0 {
		port = defaultPort
	}
	if rec := os.Getenv("PR_SIGNIN"); rec != "" { // the sign-in service, fed from a file instead of a pipe
		f := &fake{}
		f.locked.Store(1)
		s := newSignInServer(f, port, "dev")
		share := func() {
			var r signinRecord
			b, _ := os.ReadFile(rec)
			json.Unmarshal(b, &r)
			out, err := s.setOwner("S-1-5-21-1", r)
			if err != nil {
				log.Fatal(err)
			}
			if len(out.Quick) > 0 {
				b, _ = json.Marshal(out)
				os.WriteFile(rec+".quick", b, 0600)
			}
		}
		share()
		go s.listen()
		fmt.Println("SERVICE")
		for {
			time.Sleep(500 * time.Millisecond)
			share()
		}
	}
	s, err := newServer(&fake{}, os.Args[1], port)
	if err != nil {
		log.Fatal(err)
	}
	if v := os.Getenv("PR_CFAPI"); v != "" {
		cfAPI = v
	}
	if v := os.Getenv("PR_RELAY"); v != "" {
		s.cfg.Relay = &relayConfig{URL: v, Room: "0123456789abcdef0123456789abcdef", Key: "testkey"}
	}
	if rec := os.Getenv("PR_SHARE"); rec != "" {
		go func() {
			for ; ; time.Sleep(300 * time.Millisecond) {
				b, _ := json.Marshal(s.signinRecord())
				os.WriteFile(rec+".tmp", b, 0600)
				os.Rename(rec+".tmp", rec)
				var q signinReply
				if b, err := os.ReadFile(rec + ".quick"); err == nil && json.Unmarshal(b, &q) == nil {
					s.takeQuick(q)
					os.Remove(rec + ".quick")
				}
			}
		}()
	}
	if o := os.Getenv("PR_OFFER"); o != "" { // stands in for the right-click menu
		go func() {
			for ; ; time.Sleep(100 * time.Millisecond) {
				if b, err := os.ReadFile(o); err == nil {
					os.Remove(o)
					for _, p := range strings.Split(strings.TrimSpace(string(b)), "\n") {
						go s.offerFiles([]string{p})
					}
				}
			}
		}()
	}
	go s.listen()
	go s.linkLoop()
	go s.relayLoop(s.relayCfg)
	u, err := s.startUI()
	if err != nil {
		log.Fatal(err)
	}
	fmt.Println("UI", u)
	select {}
}
