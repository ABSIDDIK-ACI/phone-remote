//go:build !windows

package main

// Stand-in used only to test the protocol on a development machine. It types and unlocks nothing.
import (
	"encoding/json"
	"errors"
	"fmt"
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
}

func say(f string, a ...any)            { fmt.Printf("ACT "+f+"\n", a...) }
func (f *fake) Move(x, y int)           { say("move %d %d", x, y) }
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
func (f *fake) BluetoothAddr() string { return "" }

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
	go s.relayLoop(s.relayCfg)
	u, err := s.startUI()
	if err != nil {
		log.Fatal(err)
	}
	fmt.Println("UI", u)
	select {}
}
