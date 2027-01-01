package main

// New versions come from the project's public releases. update.json names the version and the two
// files, and is signed with a key that is not on GitHub, so nobody who only gets hold of the
// release page can put another program on a PC.
import (
	"bytes"
	"context"
	"crypto/ecdsa"
	"crypto/sha256"
	"crypto/x509"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"io"
	"log"
	"net/http"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"time"
)

// Tests build with their own values.
var (
	version    = "1.18.0"
	updateBase = "https://github.com/ABSIDDIK-ACI/phone-remote/releases/"
	updateKey  = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAE2tk0iqGSngGeozogSf5NpGL3R6MT7Xo8ds8WkuPGTwtROVp3mYu+kVSUFNMO5iNBUPQzyu+lSfqmtw10FKZr0w=="
)

const setupName = "PhoneRemoteSetup.exe"

type release struct {
	V     string   `json:"v"`
	Notes []string `json:"notes"`
	Exe   struct {
		Size int64  `json:"size"`
		Sha  string `json:"sha"`
	} `json:"exe"`
}

type updater struct { // guarded by server.mu
	next    *release
	state   string // "", check, get, run
	percent int
	err     string
	checked time.Time
}

// numbers reads 1.18.0; anything else is no version.
func numbers(v string) ([3]int, bool) {
	var n [3]int
	p := strings.Split(v, ".")
	if len(p) != 3 {
		return n, false
	}
	for i, x := range p {
		k, err := strconv.Atoi(x)
		if err != nil || k < 0 || k > 9999 || strconv.Itoa(k) != x {
			return n, false
		}
		n[i] = k
	}
	return n, true
}

func newer(a, b string) bool {
	x, ok := numbers(a)
	y, ok2 := numbers(b)
	if !ok || !ok2 {
		return false
	}
	for i := range x {
		if x[i] != y[i] {
			return x[i] > y[i]
		}
	}
	return false
}

func readRelease(b []byte) (*release, error) {
	bad := errors.New("The update information could not be trusted, so it was not used.")
	var o struct{ D, S string }
	if json.Unmarshal(b, &o) != nil {
		return nil, bad
	}
	k, err := base64.StdEncoding.DecodeString(updateKey)
	if err != nil {
		return nil, err
	}
	pub, err := x509.ParsePKIXPublicKey(k)
	if err != nil {
		return nil, err
	}
	sig, err := base64.StdEncoding.DecodeString(o.S)
	h := sha256.Sum256([]byte(o.D))
	if err != nil || !ecdsa.VerifyASN1(pub.(*ecdsa.PublicKey), h[:], sig) {
		return nil, bad
	}
	r := &release{}
	if json.Unmarshal([]byte(o.D), r) != nil || r.Exe.Size <= 0 || r.Exe.Size > 200<<20 || len(r.Exe.Sha) != 64 {
		return nil, bad
	}
	if _, ok := numbers(r.V); !ok {
		return nil, bad
	}
	return r, nil
}

var errNoUpdates = errors.New("GitHub could not be reached. Check the internet and try again.")

func fetch(ctx context.Context, path string) (io.ReadCloser, error) {
	q, err := http.NewRequestWithContext(ctx, "GET", updateBase+path, nil)
	if err != nil {
		return nil, err
	}
	q.Header.Set("User-Agent", "PhoneRemote")
	r, err := http.DefaultClient.Do(q)
	if err != nil {
		log.Println("update:", err)
		return nil, errNoUpdates
	}
	if r.StatusCode != 200 {
		r.Body.Close()
		log.Println("update:", path, r.Status)
		return nil, errNoUpdates
	}
	return r.Body, nil
}

func (s *server) checkUpdate() error {
	s.mu.Lock()
	if s.upd.state != "" {
		s.mu.Unlock()
		return nil
	}
	s.upd.state = "check"
	s.mu.Unlock()
	r, err := func() (*release, error) {
		ctx, stop := context.WithTimeout(context.Background(), 30*time.Second)
		defer stop()
		b, err := fetch(ctx, "latest/download/update.json")
		if err != nil {
			return nil, err
		}
		defer b.Close()
		d, err := io.ReadAll(io.LimitReader(b, 64<<10))
		if err != nil {
			return nil, errNoUpdates
		}
		return readRelease(d)
	}()
	s.mu.Lock()
	defer s.mu.Unlock()
	s.upd.state = ""
	if err != nil {
		return err
	}
	s.upd.checked, s.upd.next, s.upd.err = time.Now(), nil, ""
	if newer(r.V, version) {
		s.upd.next = r
	}
	return nil
}

// updateLoop looks a few times a day and tells once about each version.
func (s *server) updateLoop(first, every time.Duration) {
	for wait := first; ; wait = every {
		time.Sleep(wait)
		s.mu.Lock()
		off := s.cfg.NoUpdates
		s.mu.Unlock()
		if off {
			continue
		}
		if err := s.checkUpdate(); err != nil {
			log.Println("update check:", err)
			continue
		}
		s.mu.Lock()
		n, tell := s.upd.next, false
		if n != nil && s.cfg.Told != n.V {
			s.cfg.Told, tell = n.V, true
			s.save()
		}
		s.mu.Unlock()
		if tell {
			s.p.Notify("Version " + n.V + " is ready. Click here, then choose Update.")
		}
	}
}

func (s *server) startUpdate() error {
	for _, m := range s.moveList() {
		if m["state"] == "run" || m["state"] == "wait" {
			return errors.New("Files are still being copied. Update when they are done.")
		}
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.upd.next == nil || s.upd.state != "" {
		return errors.New("There is nothing to install now.")
	}
	s.upd.state, s.upd.percent, s.upd.err = "get", 0, ""
	go s.install(s.upd.next)
	return nil
}

func (s *server) install(r *release) {
	f, err := s.download(r)
	if err == nil {
		defer f.Close() // kept open so that no other program can change the file before it runs
		s.mu.Lock()
		s.upd.state = "run"
		s.mu.Unlock()
		log.Println("installing", r.V)
		if err = s.p.RunSetup(f.Name()); err == nil {
			time.Sleep(3 * time.Minute) // setup ends this program and starts the new one
			err = errors.New("The update was not installed. Try again.")
		}
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	log.Println("update:", err)
	s.upd.state, s.upd.err = "", err.Error()
}

func (s *server) updateDir() string { return filepath.Join(filepath.Dir(s.path), "update") }

// download returns the checked setup file, open.
func (s *server) download(r *release) (*os.File, error) {
	ctx, stop := context.WithTimeout(context.Background(), 30*time.Minute)
	defer stop()
	b, err := fetch(ctx, "download/v"+r.V+"/"+setupName)
	if err != nil {
		return nil, err
	}
	defer b.Close()
	if err := os.MkdirAll(s.updateDir(), 0700); err != nil {
		return nil, err
	}
	p := filepath.Join(s.updateDir(), setupName)
	w, err := os.OpenFile(p, os.O_CREATE|os.O_TRUNC|os.O_WRONLY, 0700)
	if err != nil {
		return nil, err
	}
	in, buf, n := io.LimitReader(b, r.Exe.Size+1), make([]byte, 64<<10), int64(0)
	for {
		k, e := in.Read(buf)
		if _, err := w.Write(buf[:k]); err != nil {
			w.Close()
			return nil, err
		}
		n += int64(k)
		s.mu.Lock()
		s.upd.percent = int(min(n*100/r.Exe.Size, 100))
		s.mu.Unlock()
		if e == io.EOF {
			break
		} else if e != nil {
			w.Close()
			return nil, errors.New("The download stopped. Try again.")
		}
	}
	if err := w.Close(); err != nil {
		return nil, err
	}
	f, err := openLocked(p) // from here on nobody can change it, so check it now
	if err != nil {
		return nil, err
	}
	h := sha256.New()
	want, _ := hex.DecodeString(r.Exe.Sha)
	if k, err := io.Copy(h, f); err != nil || k != r.Exe.Size || !bytes.Equal(h.Sum(nil), want) {
		f.Close()
		os.Remove(p)
		return nil, errors.New("The downloaded file is damaged, so it was not installed. Try again.")
	}
	return f, nil
}

// updateState is for the settings page. The caller holds s.mu.
func (s *server) updateState() map[string]any {
	m := map[string]any{"ver": version, "auto": !s.cfg.NoUpdates, "state": s.upd.state, "percent": s.upd.percent, "err": s.upd.err, "next": "", "notes": []string{}}
	if !s.upd.checked.IsZero() {
		m["checked"] = s.upd.checked.Unix()
	}
	if s.upd.next != nil {
		m["next"], m["notes"] = s.upd.next.V, s.upd.next.Notes
	}
	return m
}
