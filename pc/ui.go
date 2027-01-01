package main

import (
	"bytes"
	"crypto/subtle"
	_ "embed"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"io"
	"net"
	"net/http"
	"strconv"
	"strings"
	"time"

	"rsc.io/qr"
)

//go:embed ui.html
var uiHTML []byte

func itoa(n int) string { return strconv.Itoa(n) }

// startUI serves the settings window to this PC only. Every call needs the random token.
func (s *server) startUI() (string, error) {
	l, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		return "", err
	}
	token := hex.EncodeToString(randBytes(24))
	host := l.Addr().String()
	mux := http.NewServeMux()
	mux.HandleFunc("GET /{$}", func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "text/html; charset=utf-8")
		w.Header().Set("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; img-src data:; connect-src 'self'; frame-ancestors 'none'")
		w.Header().Set("Referrer-Policy", "no-referrer")
		s.mu.Lock()
		theme := s.cfg.Theme
		s.mu.Unlock()
		w.Write(bytes.Replace(uiHTML, []byte(`data-theme=""`), []byte(`data-theme="`+theme+`"`), 1))
	})
	api := func(path string, f func(id, body string) (any, error)) {
		mux.HandleFunc("POST /api/"+path, func(w http.ResponseWriter, r *http.Request) {
			if subtle.ConstantTimeCompare([]byte(r.Header.Get("X-Token")), []byte(token)) != 1 {
				http.Error(w, "forbidden", http.StatusForbidden)
				return
			}
			b, _ := io.ReadAll(io.LimitReader(r.Body, 512<<10))
			v, err := f(r.URL.Query().Get("id"), string(b))
			if err != nil {
				v = map[string]any{"error": err.Error()}
			}
			w.Header().Set("Content-Type", "application/json")
			json.NewEncoder(w).Encode(v)
		})
	}
	api("state", func(_, held string) (any, error) {
		again := s.pageHolds(held)
		v := s.uiState()
		v["again"] = again
		return v, nil
	})
	api("pair", func(_, _ string) (any, error) { return s.uiPair() })
	api("unlock", func(id, _ string) (any, error) { return map[string]any{}, s.setupUnlock(id) })
	api("unlock-off", func(id, _ string) (any, error) { return map[string]any{}, s.clearUnlock(id) })
	api("away", func(id, on string) (any, error) { return map[string]any{}, s.setAway(id, on == "on") })
	api("remove", func(id, _ string) (any, error) { return map[string]any{}, s.remove(id) })
	api("admin-windows", func(_, on string) (any, error) { return map[string]any{}, s.p.SetAdminWindows(on == "on") })
	api("pc-add", func(_, body string) (any, error) {
		var q struct{ Code, Addr, Side string }
		if err := json.Unmarshal([]byte(body), &q); err != nil {
			return nil, err
		}
		n, err := s.addPC(q.Code, q.Addr, q.Side)
		return map[string]any{"name": n}, err
	})
	api("pc-side", func(id, side string) (any, error) { return map[string]any{}, s.setSide(id, side) })
	api("pc-input", func(id, body string) (any, error) {
		ses, err := s.pcSession(id)
		if err != nil {
			return nil, err
		}
		return map[string]any{}, s.screenInput(ses, body)
	})
	mux.HandleFunc("POST /api/pc-screen", func(w http.ResponseWriter, r *http.Request) { // length and frame, again and again
		if subtle.ConstantTimeCompare([]byte(r.Header.Get("X-Token")), []byte(token)) != 1 {
			http.Error(w, "forbidden", http.StatusForbidden)
			return
		}
		ses, err := s.pcSession(r.URL.Query().Get("id"))
		if err != nil {
			http.Error(w, err.Error(), http.StatusConflict)
			return
		}
		n, _ := strconv.Atoi(r.URL.Query().Get("n"))
		v := s.watch(ses, n)
		defer s.unwatch(ses, v)
		w.Header().Set("Content-Type", "application/octet-stream")
		out := http.NewResponseController(w)
		out.Flush()
		for {
			select {
			case b, ok := <-v.frames:
				if !ok || writeFrame(w, b) != nil {
					return
				}
				if len(v.frames) == 0 && out.Flush() != nil {
					return
				}
			case <-r.Context().Done():
				return
			}
		}
	})
	api("lock-input", func(_, on string) (any, error) {
		err := s.p.SetLockInput(on == "on")
		s.broadcast()
		return map[string]any{}, err
	})
	api("theme", func(_, t string) (any, error) {
		if t != "dark" && t != "light" {
			return nil, errors.New("Unknown theme.")
		}
		s.mu.Lock()
		defer s.mu.Unlock()
		s.cfg.Theme = t
		return map[string]any{}, s.save()
	})
	api("update-check", func(_, _ string) (any, error) { return map[string]any{}, s.checkUpdate() })
	api("update", func(_, _ string) (any, error) { return map[string]any{}, s.startUpdate() })
	api("update-auto", func(_, on string) (any, error) {
		s.mu.Lock()
		defer s.mu.Unlock()
		s.cfg.NoUpdates = on != "on"
		return map[string]any{}, s.save()
	})
	api("relay", func(_, token string) (any, error) { return map[string]any{}, s.setupRelay(token) })
	api("relay-off", func(_, _ string) (any, error) { return map[string]any{}, s.saveRelay(nil) })
	api("phone-folder", func(id, body string) (any, error) {
		var q struct{ Path, Name string }
		if err := json.Unmarshal([]byte(body), &q); err != nil {
			return nil, err
		}
		return s.phoneFolder(id, q.Path, q.Name)
	})
	api("phone-copy", func(id, body string) (any, error) {
		var q struct {
			Path  string
			Names []string
		}
		if err := json.Unmarshal([]byte(body), &q); err != nil {
			return nil, err
		}
		return map[string]any{}, s.copyFromPhone(id, q.Path, q.Names)
	})
	api("sync-off", func(id, body string) (any, error) { return map[string]any{}, s.syncOff(id, body) })
	api("stop", func(id, _ string) (any, error) {
		n, _ := strconv.Atoi(id)
		s.stopMove(n)
		return map[string]any{}, nil
	})
	api("offer-send", func(id, _ string) (any, error) { s.sendOffer(id); return map[string]any{}, nil })
	api("offer-drop", func(_, _ string) (any, error) { s.dropOffer(); return map[string]any{}, nil })
	api("retry", func(id, _ string) (any, error) {
		n, _ := strconv.Atoi(id)
		return map[string]any{}, s.retry(n)
	})
	api("received", func(_, _ string) (any, error) { return map[string]any{}, s.openSaved() })
	mux.HandleFunc("POST /api/send", func(w http.ResponseWriter, r *http.Request) {
		if subtle.ConstantTimeCompare([]byte(r.Header.Get("X-Token")), []byte(token)) != 1 {
			http.Error(w, "forbidden", http.StatusForbidden)
			return
		}
		v := map[string]any{}
		if err := s.sendToPhone(r.URL.Query().Get("id"), r.URL.Query().Get("name"), r.ContentLength, 0, r.Body, "", r.URL.Query().Get("k")); err != nil {
			v["error"] = err.Error()
		}
		w.Header().Set("Content-Type", "application/json")
		json.NewEncoder(w).Encode(v)
	})
	h := http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Host != host { // blocks DNS rebinding
			http.Error(w, "forbidden", http.StatusForbidden)
			return
		}
		mux.ServeHTTP(w, r)
	})
	go (&http.Server{Handler: h, ReadHeaderTimeout: 5 * time.Second}).Serve(l)
	return "http://" + host + "/#" + token, nil
}

func (s *server) uiState() map[string]any {
	s.mu.Lock()
	defer s.mu.Unlock()
	ds := []map[string]any{}
	for _, d := range s.cfg.Devices {
		via, files, browse := "", false, false
		if d.session != nil {
			via, files, browse = d.session.via, d.session.canFiles, d.session.canBrowse
			if d.session.rest {
				via += ", for notifications"
			}
		}
		ds = append(ds, map[string]any{"id": d.ID, "name": d.Name, "via": via, "seen": d.Seen.Unix(), "unlock": len(d.Sealed) > 0, "files": files, "away": d.Away, "sync": d.Sync, "browse": browse, "pc": d.PC, "link": d.Link, "trouble": d.trouble, "locked": d.Link != nil && d.session != nil && d.session.locked, "old": d.Link != nil && d.session != nil && d.session.old && d.session.canFiles})
	}
	return map[string]any{"update": s.updateState(), "wake": s.p.WakeReady(), "pc": s.name, "ips": localIPs(), "port": s.port, "net": s.netState, "signin": s.signin, "admin": s.p.AdminWindows(), "lockin": s.p.LockInput(), "pad": s.p.PadDriver(), "relay": s.cfg.Relay != nil, "relayState": s.relayState, "bt": s.p.BluetoothAddr(), "ready": s.p.UnlockReady(),
		"offer": len(s.offer.paths), "moves": s.moveList(), "saveDir": s.p.SaveDir(), "devices": ds, "pairing": s.code != "" && time.Now().Before(s.codeEnds), "paired": s.paired}
}

func (s *server) uiPair() (any, error) {
	code, ends := s.newCode()
	s.p.Discoverable(pairTTL)
	ips := localIPs()
	b, err := json.Marshal(map[string]any{"v": 1, "c": code, "h": ips, "p": s.port, "b": s.p.BluetoothAddr(), "n": s.name})
	if err != nil {
		return nil, err
	}
	q, err := qr.Encode(string(b), qr.M)
	if err != nil {
		return nil, err
	}
	q.Scale = 6
	return map[string]any{"qr": "data:image/png;base64," + base64.StdEncoding.EncodeToString(q.PNG()),
		"code": code[:5] + "-" + code[5:10] + "-" + code[10:15] + "-" + code[15:], "ends": ends.Unix(), "host": strings.Join(ips, ", ")}, nil
}
