//go:build !windows

package main

import (
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/sha256"
	"crypto/x509"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"os"
	"strings"
	"testing"
	"time"
)

func TestNewer(t *testing.T) {
	for _, c := range []struct {
		a, b string
		want bool
	}{{"1.12.0", "1.11.9", true}, {"1.10.0", "1.9.0", true}, {"2.0.0", "1.99.9", true}, {"1.12.0", "1.12.0", false}, {"1.11.0", "1.12.0", false}, {"1.13", "1.12.0", false}, {"1.13.0-x", "1.12.0", false}, {"", "1.0.0", false}, {"1.013.0", "1.12.0", false}, {"../1.2", "1.0.0", false}} {
		if newer(c.a, c.b) != c.want {
			t.Error(c)
		}
	}
}

func TestUpdate(t *testing.T) {
	k, _ := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	other, _ := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	pub, _ := x509.MarshalPKIXPublicKey(&k.PublicKey)
	exe := []byte(strings.Repeat("setup", 50000))
	sum := sha256.Sum256(exe)
	sign := func(k *ecdsa.PrivateKey, v string) []byte {
		d := `{"v":"` + v + `","notes":["নতুন"],"exe":{"size":250000,"sha":"` + hex.EncodeToString(sum[:]) + `"}}`
		h := sha256.Sum256([]byte(d))
		s, _ := ecdsa.SignASN1(rand.Reader, k, h[:])
		b, _ := json.Marshal(map[string]string{"d": d, "s": base64.StdEncoding.EncodeToString(s)})
		return b
	}
	var page, file []byte
	h := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/latest/download/update.json":
			if page == nil {
				w.WriteHeader(404)
				return
			}
			w.Write(page)
		case "/download/v9.0.0/PhoneRemoteSetup.exe":
			w.Write(file)
		default:
			w.WriteHeader(404)
		}
	}))
	defer h.Close()
	b0, k0 := updateBase, updateKey
	defer func() { updateBase, updateKey = b0, k0 }()
	updateBase, updateKey = h.URL+"/", base64.StdEncoding.EncodeToString(pub)
	s, err := newServer(&fake{}, t.TempDir(), 0)
	if err != nil {
		t.Fatal(err)
	}
	state := func() map[string]any { s.mu.Lock(); defer s.mu.Unlock(); return s.updateState() }
	if s.checkUpdate() != errNoUpdates {
		t.Error("no release page")
	}
	page = sign(other, "9.0.0")
	if err := s.checkUpdate(); err == nil || !strings.Contains(err.Error(), "trusted") || state()["next"] != "" {
		t.Error("a release signed by someone else was taken", err)
	}
	page = []byte(strings.Replace(string(sign(k, "9.0.0")), "9.0.0", "9.0.1", 1))
	if s.checkUpdate() == nil {
		t.Error("a changed release was taken")
	}
	page = sign(k, "1.0.0")
	if err := s.checkUpdate(); err != nil || state()["next"] != "" || s.startUpdate() == nil {
		t.Error("an older version was offered", err)
	}
	page = sign(k, "9.0.0")
	if err := s.checkUpdate(); err != nil || state()["next"] != "9.0.0" {
		t.Fatal("not found", err)
	}
	file = append([]byte("X"), exe[1:]...)
	r := s.upd.next

	if f, err := s.download(r); err == nil || !strings.Contains(err.Error(), "damaged") {
		t.Error("a changed file was taken", f)
	}
	for _, bad := range [][]byte{exe[:1000], append(append([]byte{}, exe...), 1)} {
		file = bad
		if _, err := s.download(r); err == nil {
			t.Error("wrong size was taken")
		}
	}
	if l, _ := os.ReadDir(s.updateDir()); len(l) != 0 {
		t.Error("a bad file was left behind")
	}
	file = exe
	s.moves = []*move{{state: "run"}}
	if s.startUpdate() == nil {
		t.Error("updates while files are copied")
	}
	s.moves = nil
	if err := s.startUpdate(); err != nil {
		t.Fatal(err)
	}
	for i := 0; i < 100 && state()["state"] != "run"; i++ {
		time.Sleep(20 * time.Millisecond)
	}
	if state()["state"] != "run" || s.startUpdate() == nil {
		t.Error("setup did not start", state())
	}
}
