package main

import (
	"bytes"
	"os"
	"testing"
	"time"
	"unsafe"

	"golang.org/x/sys/windows"
	"golang.org/x/sys/windows/registry"
)

func TestLayouts(t *testing.T) {
	for n, v := range map[string][2]uintptr{"mouse": {unsafe.Sizeof(mouseInput{}), 40}, "key": {unsafe.Sizeof(keyInput{}), 40}, "keyFlags": {unsafe.Offsetof(keyInput{}.flags), 12},
		"queryset": {unsafe.Sizeof(wsaQuerySet{}), 120}, "csaddr": {unsafe.Sizeof(csaddrInfo{}), 40}, "wndclass": {unsafe.Sizeof(wndClass{}), 80}, "notify": {unsafe.Sizeof(notifyData{}), 976}, "credui": {unsafe.Sizeof(creduiInfo{}), 40}} {
		if v[0] != v[1] {
			t.Errorf("%s: %d want %d", n, v[0], v[1])
		}
	}
}

func TestDPAPI(t *testing.T) {
	w := &win{}
	e, err := w.Protect([]byte("abc"))
	if err != nil || bytes.Contains(e, []byte("abc")) {
		t.Fatal(err)
	}
	if d, err := w.Unprotect(e); err != nil || string(d) != "abc" {
		t.Fatal(d, err)
	}
}

func TestBestApp(t *testing.T) {
	m := map[string]string{"Google Chrome": "", "Word": "", "WordPad": "", "Microsoft Edge": "", "File Explorer": "", "PowerPoint": "", "VLC media player": "", "Remote Desktop Connection": ""}
	for q, want := range map[string]string{"chrome": "Google Chrome", "word": "Word", "power point": "PowerPoint", "vlc": "VLC media player", "edge": "Microsoft Edge", "file explorer": "File Explorer", "zzz": "", "m": ""} {
		if got, _ := bestApp(plain(q), m); got != want {
			t.Errorf("%s: %q want %q", q, got, want)
		}
	}
}

func TestSystem(t *testing.T) {
	u, err := currentUser()
	t.Log(u, err, "locked", (&win{}).Locked(), "session", sessionID(), localIPs())
	if err := (&win{}).Key("nope", nil); err == nil {
		t.Error("unknown key accepted")
	}
	if _, err := (&win{}).Open("no such app"); err == nil {
		t.Error("opened a missing app")
	}
	for k := range keys {
		if _, ok := keyCode(k); !ok {
			t.Error(k)
		}
	}
}

// Needs tests/signin_sim.exe running.
func TestPipe(t *testing.T) {
	if os.Getenv("SIM") == "" {
		t.Skip()
	}
	u, _ := currentUser()
	t.Log("owner check:", sendToSignIn(pipeName(sessionID()), u, []byte("x"), true))
	time.Sleep(700 * time.Millisecond)
	for i := 0; i < 2; i++ {
		if err := sendToSignIn(pipeName(sessionID()), u, []byte("Pä55 পাস😀"), false); err != nil {
			t.Fatal(err)
		}
		time.Sleep(700 * time.Millisecond)
	}
}

// Needs the installed sign-in service running.
func TestShare(t *testing.T) {
	if os.Getenv("SVC") == "" {
		t.Skip()
	}
	w := &win{}
	s := &server{p: w}
	k, _ := w.Protect(bytes.Repeat([]byte{7}, 32))
	s.cfg = config{PCID: "ab", Devices: []*device{{ID: "0102030405060708090a0b0c0d0e0f10", Name: "Test phone", Key: k, User: "x", Sealed: []byte("sealed")}, {ID: "ff", Name: "No unlock", Key: k}}}
	t.Log("owner check:", shareOnce(s, true))
	if err := shareOnce(s, false); err != nil {
		t.Fatal(err)
	}
	kk, err := registry.OpenKey(registry.LOCAL_MACHINE, signinKey, registry.QUERY_VALUE|registry.WOW64_64KEY)
	if err != nil {
		t.Fatal(err)
	}
	n, _ := kk.ReadValueNames(0)
	if len(n) != 1 {
		t.Fatal(n)
	}
	b, _, _ := kk.GetBinaryValue(n[0])
	if bytes.Contains(b, []byte("Test phone")) {
		t.Error("stored in the clear")
	}
	t.Log("stored for", n[0])
	s2 := newSignInServer(bootWin{&win{atBoot: &bootState{}}}, 1, "x") // as after a restart
	loadOwners(s2)
	if len(s2.cfg.Devices) != 2 || s2.cfg.Devices[0].Name != "Test phone" {
		t.Error("not loaded again", s2.cfg.Devices)
	}
	u, ok := consoleUser()
	t.Log("console user", u, ok)
	wakeSignIn(windows.WTSGetActiveConsoleSessionId())
	s.cfg.Devices = nil
	if err := shareOnce(s, false); err != nil {
		t.Fatal(err)
	}
	if n, _ := kk.ReadValueNames(0); len(n) != 0 {
		t.Error("not removed", n)
	}
}

func TestBootState(t *testing.T) {
	b := &bootState{since: time.Now()}
	if b.first(time.Now()) || !b.first(time.Now().Add(4*time.Second)) {
		t.Error("handover")
	}
}
