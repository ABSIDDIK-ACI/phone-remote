package main

// Internet mode: the PC keeps one outgoing connection to the user's own relay on Cloudflare.
// Every phone that arrives there gets a channel, and each channel runs the same encrypted
// handshake as Wi-Fi and Bluetooth, so the relay only ever sees sealed bytes.
import (
	"bytes"
	"context"
	_ "embed"
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"mime/multipart"
	"net/http"
	"net/textproto"
	"strings"
	"sync"
	"time"

	"github.com/gorilla/websocket"
)

//go:embed relay.js
var relayJS []byte

const viaInternet = "Internet"

type relayConfig struct {
	URL  string `json:"u"` // wss://name.account.workers.dev
	Room string `json:"r"`
	Key  string `json:"k"`
}

type relayLink struct {
	ws  *websocket.Conn
	wmu sync.Mutex
	mu  sync.Mutex
	ch  map[uint32]*relayChan
}

func (r *relayLink) write(kind int, b []byte) error {
	r.wmu.Lock()
	defer r.wmu.Unlock()
	r.ws.SetWriteDeadline(time.Now().Add(15 * time.Second))
	return r.ws.WriteMessage(kind, b)
}

type relayChan struct {
	l    *relayLink
	id   uint32
	in   chan []byte
	rest []byte
	done chan struct{}
	once sync.Once
}

func (c *relayChan) Read(b []byte) (int, error) {
	for len(c.rest) == 0 {
		select {
		case c.rest = <-c.in:
		case <-c.done:
			return 0, io.EOF
		}
	}
	n := copy(b, c.rest)
	c.rest = c.rest[n:]
	return n, nil
}

func (c *relayChan) Write(b []byte) (int, error) {
	select {
	case <-c.done:
		return 0, io.ErrClosedPipe
	default:
	}
	m := make([]byte, 4+len(b))
	binary.BigEndian.PutUint32(m, c.id)
	copy(m[4:], b)
	if err := c.l.write(websocket.BinaryMessage, m); err != nil {
		return 0, err
	}
	return len(b), nil
}

func (c *relayChan) end() { c.once.Do(func() { close(c.done) }) }

func (c *relayChan) Close() error {
	c.end()
	c.l.mu.Lock()
	_, known := c.l.ch[c.id]
	delete(c.l.ch, c.id)
	c.l.mu.Unlock()
	if known {
		return c.l.write(websocket.TextMessage, []byte(fmt.Sprintf(`{"close":%d}`, c.id)))
	}
	return nil
}

func (s *server) relayCfg() *relayConfig {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.cfg.Relay
}

func (s *server) setRelayState(v string) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	changed := s.relayState != v
	s.relayState = v
	return changed
}

// relayLoop keeps the connection up while internet mode is on and this user has the screen.
func (s *server) relayLoop(get func() *relayConfig) {
	wait := time.Second
	for {
		cfg := get()
		if cfg == nil || !s.p.Active() {
			s.setRelayState("")
			wait = time.Second
			time.Sleep(time.Second)
			continue
		}
		start := time.Now()
		err := s.relayOnce(cfg, get)
		if get() == cfg && s.setRelayState("not reachable, trying again") {
			log.Println("internet:", err)
		}
		if time.Since(start) > time.Minute {
			wait = time.Second
		}
		for end := time.Now().Add(wait); time.Now().Before(end) && get() == cfg; {
			time.Sleep(250 * time.Millisecond)
		}
		wait = min(wait*2, time.Minute)
	}
}

func relayHeader(key string) http.Header { return http.Header{"Authorization": {"Bearer " + key}} }

func (s *server) relayOnce(cfg *relayConfig, get func() *relayConfig) error {
	d := websocket.Dialer{Proxy: http.ProxyFromEnvironment, HandshakeTimeout: 15 * time.Second}
	ws, _, err := d.Dial(cfg.URL+"/v1/"+cfg.Room+"/pc", relayHeader(cfg.Key))
	if err != nil {
		return err
	}
	l := &relayLink{ws: ws, ch: map[uint32]*relayChan{}}
	stop := make(chan struct{})
	defer func() {
		close(stop)
		ws.Close()
		l.mu.Lock()
		for id, c := range l.ch {
			c.end()
			delete(l.ch, id)
		}
		l.mu.Unlock()
	}()
	s.setRelayState("on")
	log.Println("internet: connected to the relay")
	ws.SetReadLimit(80 << 10)
	go func() { // keep alive, and leave when switched off or when another user has the screen
		for n := 1; ; n++ {
			select {
			case <-stop:
				return
			case <-time.After(time.Second):
			}
			if get() != cfg || !s.p.Active() {
				ws.Close()
				return
			}
			if n%25 == 0 && l.write(websocket.TextMessage, []byte("ping")) != nil {
				ws.Close()
				return
			}
		}
	}()
	for {
		ws.SetReadDeadline(time.Now().Add(70 * time.Second))
		kind, b, err := ws.ReadMessage()
		if err != nil {
			return err
		}
		if kind == websocket.TextMessage {
			var m struct{ Open, Close *uint32 }
			if json.Unmarshal(b, &m) != nil {
				continue // the answer to our ping
			}
			if m.Open != nil {
				c := &relayChan{l: l, id: *m.Open, in: make(chan []byte, 256), done: make(chan struct{})}
				l.mu.Lock()
				l.ch[c.id] = c
				l.mu.Unlock()
				go s.serve(c, viaInternet)
			}
			if m.Close != nil {
				l.mu.Lock()
				if c := l.ch[*m.Close]; c != nil {
					c.end()
					delete(l.ch, c.id)
				}
				l.mu.Unlock()
			}
			continue
		}
		if len(b) < 5 {
			continue
		}
		l.mu.Lock()
		c := l.ch[binary.BigEndian.Uint32(b)]
		l.mu.Unlock()
		if c == nil {
			continue
		}
		select {
		case c.in <- b[4:]:
		default: // a phone that floods is cut off and does not slow the others
			go c.Close()
		}
	}
}

// ---- setting up the relay in the user's own Cloudflare account ----

var cfAPI = "https://api.cloudflare.com/client/v4"

type cfReply struct {
	Success bool            `json:"success"`
	Errors  []cfError       `json:"errors"`
	Result  json.RawMessage `json:"result"`
}
type cfError struct {
	Code    int    `json:"code"`
	Message string `json:"message"`
}

func cfCall(ctx context.Context, token, method, path, ctype string, body io.Reader, out any) error {
	r, err := http.NewRequestWithContext(ctx, method, cfAPI+path, body)
	if err != nil {
		return err
	}
	r.Header.Set("Authorization", "Bearer "+token)
	if ctype != "" {
		r.Header.Set("Content-Type", ctype)
	}
	res, err := http.DefaultClient.Do(r)
	if err != nil {
		return errors.New("Cloudflare could not be reached. Check the PC's internet connection.")
	}
	defer res.Body.Close()
	b, err := io.ReadAll(io.LimitReader(res.Body, 4<<20))
	if err != nil {
		return err
	}
	var v cfReply
	if json.Unmarshal(b, &v) != nil {
		return fmt.Errorf("Cloudflare answered with an error (%d).", res.StatusCode)
	}
	if !v.Success {
		if res.StatusCode == 401 || res.StatusCode == 403 {
			return errors.New("Cloudflare did not accept this token. Create a new one with the link and copy all of it.")
		}
		if len(v.Errors) > 0 {
			return fmt.Errorf("Cloudflare said: %s (%d)", v.Errors[0].Message, v.Errors[0].Code)
		}
		return fmt.Errorf("Cloudflare answered with an error (%d).", res.StatusCode)
	}
	if out != nil {
		return json.Unmarshal(v.Result, out)
	}
	return nil
}

func relayUpload(key string, first bool) (string, *bytes.Buffer, error) {
	meta := map[string]any{"main_module": "relay.js", "compatibility_date": "2026-06-01", "bindings": []map[string]string{
		{"type": "durable_object_namespace", "name": "RELAY", "class_name": "Relay"},
		{"type": "secret_text", "name": "ACCESS", "text": key}}}
	if first {
		meta["migrations"] = map[string]any{"new_tag": "v1", "new_sqlite_classes": []string{"Relay"}}
	}
	mj, err := json.Marshal(meta)
	if err != nil {
		return "", nil, err
	}
	buf := &bytes.Buffer{}
	w := multipart.NewWriter(buf)
	if err := w.WriteField("metadata", string(mj)); err != nil {
		return "", nil, err
	}
	h := textproto.MIMEHeader{"Content-Disposition": {`form-data; name="relay.js"; filename="relay.js"`}, "Content-Type": {"application/javascript+module"}}
	p, err := w.CreatePart(h)
	if err != nil {
		return "", nil, err
	}
	p.Write(relayJS)
	return w.FormDataContentType(), buf, w.Close()
}

// setupRelay uses the token once and does not keep it.
func (s *server) setupRelay(token string) error {
	token = strings.TrimSpace(token)
	if len(token) < 20 || strings.ContainsAny(token, " \r\n\t") {
		return errors.New("Paste the whole token from Cloudflare.")
	}
	ctx, cancel := context.WithTimeout(context.Background(), 90*time.Second)
	defer cancel()
	var accounts []struct{ ID, Name string }
	if err := cfCall(ctx, token, "GET", "/accounts", "", nil, &accounts); err != nil {
		return err
	}
	if len(accounts) == 0 {
		return errors.New("This token has no access to your Cloudflare account. Create a new one with the link.")
	}
	base := "/accounts/" + accounts[0].ID + "/workers"
	var sub struct{ Subdomain string }
	if err := cfCall(ctx, token, "GET", base+"/subdomain", "", nil, &sub); err != nil || sub.Subdomain == "" { // new accounts have none yet
		name, _ := json.Marshal(map[string]string{"subdomain": "remote-" + hex.EncodeToString(randBytes(5))})
		if err := cfCall(ctx, token, "PUT", base+"/subdomain", "application/json", bytes.NewReader(name), &sub); err != nil {
			return err
		}
	}
	script := "phone-remote-" + s.cfg.PCID[:8]
	var scripts []struct {
		ID  string `json:"id"`
		Tag string `json:"migration_tag"`
	}
	if err := cfCall(ctx, token, "GET", base+"/scripts", "", nil, &scripts); err != nil {
		return err
	}
	first := true
	for _, x := range scripts {
		if x.ID == script && x.Tag != "" {
			first = false
		}
	}
	cfg := &relayConfig{URL: "wss://" + script + "." + sub.Subdomain + ".workers.dev", Room: hex.EncodeToString(randBytes(16)), Key: hex.EncodeToString(randBytes(32))}
	ctype, body, err := relayUpload(cfg.Key, first)
	if err != nil {
		return err
	}
	if err := cfCall(ctx, token, "PUT", base+"/scripts/"+script, ctype, body, nil); err != nil {
		return err
	}
	if err := cfCall(ctx, token, "POST", base+"/scripts/"+script+"/subdomain", "application/json", strings.NewReader(`{"enabled":true,"previews_enabled":false}`), nil); err != nil {
		return err
	}
	return s.saveRelay(cfg)
}

func (s *server) saveRelay(c *relayConfig) error {
	s.mu.Lock()
	s.cfg.Relay = c
	if c != nil {
		s.relayState = "starting, this can take a few minutes the first time"
	}
	err := s.save()
	s.mu.Unlock()
	s.broadcast() // nearby phones learn the address, or forget it
	return err
}
