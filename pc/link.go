package main

// Another PC on the same desk. This PC joins it the way a phone does, with a one-time code, and then
// sends it mouse and keyboard, shows its screen and copies files. It works over the local network only.
//
// Besides the phone's messages, a linked PC understands:
//   in k,x        the pointer comes in at edge k (l r t b), x is the place along it, 0 to 65535
//   mv x,y        pixels, counted from where the pointer is
//   kd x,y,b,ok   one key: Windows key code, scan code, b "e" for an extended key, ok when it goes down
//   leave         the pointer went back
// and answers out k,x when the pointer is pushed back over the edge where it came in.
import (
	"bytes"
	"crypto/ecdh"
	"crypto/hkdf"
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"image"
	"io"
	"log"
	"net"
	"strings"
	"time"
)

// link is the other PC, kept in the device entry of a PC that this one controls.
type link struct {
	PCID string `json:"pcId"`
	Addr string `json:"addr"` // where it answered last
	Side string `json:"side"` // l r t b: where it stands next to this PC; empty when only chosen by name
}

var errNoPC = errors.New("The other PC did not answer. Check that Phone Remote is open there and that both PCs are on the same network.")
var errRefused = errors.New("refused")

// clientHandshake is the other half of serverHandshake.
func clientHandshake(rw io.ReadWriteCloser, mode byte, id [16]byte, psk []byte) (*secureConn, error) {
	priv, err := ecdh.P256().GenerateKey(rand.Reader)
	if err != nil {
		return nil, err
	}
	hello := append([]byte(magic), mode)
	hello = append(hello, id[:]...)
	hello = append(hello, randBytes(32)...)
	hello = append(hello, priv.PublicKey().Bytes()...)
	if err := writeFrame(rw, hello); err != nil {
		return nil, err
	}
	r, err := readFrame(rw, 256)
	if err != nil {
		return nil, err
	}
	if len(r) == 5 && string(r[:4]) == magic {
		return nil, errRefused
	}
	if len(r) != 5+32+65+32 || string(r[:5]) != magic+"\x00" {
		return nil, errors.New("not Phone Remote")
	}
	reply, theirs := r[:102], r[102:]
	peer, err := ecdh.P256().NewPublicKey(reply[37:])
	if err != nil {
		return nil, err
	}
	shared, err := priv.ECDH(peer)
	if err != nil {
		return nil, err
	}
	th := sha256.Sum256(append(append([]byte{}, hello...), reply...))
	okm, err := hkdf.Key(sha256.New, append(shared, psk...), th[:], "phone-remote v1", 128)
	if err != nil {
		return nil, err
	}
	if !hmac.Equal(theirs, mac(okm[64:96], "server")) {
		return nil, errors.New("the other PC failed the key check")
	}
	if err := writeFrame(rw, mac(okm[96:], "client")); err != nil {
		return nil, err
	}
	return &secureConn{rw: rw, enc: gcm(okm[:32]), dec: gcm(okm[32:64])}, nil
}

// ---- finding the other PC ----

// codeTag lets the PC that shows a code be found by it. The code cannot be worked out from it.
func codeTag(code string) string {
	k, err := hkdf.Key(sha256.New, []byte(code), []byte("phone-remote find"), "tag", 16)
	if err != nil {
		panic(err)
	}
	return hex.EncodeToString(k)
}

func (s *server) showsCode(tag string) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.owners == nil && s.code != "" && time.Now().Before(s.codeEnds) && codeTag(s.code) == tag
}

// seek asks the local network and returns the address of the PC that knows the answer.
func seek(ask, want string, port int, wait time.Duration) string {
	u, err := net.ListenUDP("udp4", nil)
	if err != nil {
		return ""
	}
	defer u.Close()
	to := []net.IP{net.IPv4bcast}
	ifs, _ := net.Interfaces()
	for _, i := range ifs {
		if i.Flags&net.FlagUp == 0 {
			continue
		}
		as, _ := i.Addrs()
		for _, a := range as {
			if n, ok := a.(*net.IPNet); ok && n.IP.To4() != nil && len(n.Mask) == 4 {
				ip := make(net.IP, 4)
				for k := range ip {
					ip[k] = n.IP.To4()[k] | ^n.Mask[k]
				}
				to = append(to, ip)
			}
		}
	}
	end := time.Now().Add(wait)
	b := make([]byte, 128)
	for time.Now().Before(end) {
		for _, ip := range to {
			u.WriteToUDP([]byte(ask), &net.UDPAddr{IP: ip, Port: port})
		}
		u.SetReadDeadline(time.Now().Add(400 * time.Millisecond))
		for {
			n, a, err := u.ReadFromUDP(b)
			if err != nil {
				break
			}
			if string(b[:n]) == want {
				return net.JoinHostPort(a.IP.String(), itoa(a.Port))
			}
		}
	}
	return ""
}

// nearby accepts only addresses of a local network, so that nothing is sent over the internet.
func nearby(addr string) bool {
	h, _, err := net.SplitHostPort(addr)
	ip := net.ParseIP(h)
	return err == nil && ip != nil && ip.To4() != nil && (ip.IsPrivate() || ip.IsLoopback() || ip.IsLinkLocalUnicast())
}

func dialPC(addr string) (net.Conn, error) {
	if !nearby(addr) {
		return nil, errors.New("Use the address of a PC on the same network, such as 192.168.0.12.")
	}
	c, err := net.DialTimeout("tcp4", addr, 3*time.Second)
	if err == nil {
		c.(*net.TCPConn).SetNoDelay(true)
	}
	return c, err
}

// addPC joins the PC that shows this code. addr may be empty.
func (s *server) addPC(code, addr, side string) (string, error) {
	code = strings.Map(func(r rune) rune {
		if strings.ContainsRune(alphabet, r) {
			return r
		}
		return -1
	}, strings.ToUpper(code))
	if len(code) != 20 {
		return "", errors.New("The code has 20 letters and numbers. Choose Show code on the other PC and type it here.")
	}
	if s.showsCode(codeTag(code)) {
		return "", errors.New("This is the code of this PC. Type the code that the other PC shows.")
	}
	if addr = strings.TrimSpace(addr); addr == "" {
		tag := codeTag(code)
		if addr = seek("PRMQ2"+tag, "PRMR2"+tag, s.port, 4*time.Second); addr == "" {
			return "", errors.New("The PC that shows this code was not found. Type its address too. It is shown next to the code.")
		}
	} else if _, _, err := net.SplitHostPort(addr); err != nil {
		addr = net.JoinHostPort(addr, itoa(s.port))
	}
	rw, err := dialPC(addr)
	if err != nil {
		if nearby(addr) {
			err = errNoPC
		}
		return "", err
	}
	defer rw.Close()
	rw.SetDeadline(time.Now().Add(10 * time.Second))
	c, err := clientHandshake(rw, modePair, [16]byte{}, pairKey(code))
	if err != nil {
		return "", errors.New("The code was not accepted. Choose Show code on the other PC again and type the new code.")
	}
	c.send(map[string]any{"t": "pair", "s": s.name, "k": "pc"})
	b, err := c.recv()
	var r struct{ T, ID, Key, PC, PCID string }
	if err == nil {
		err = json.Unmarshal(b, &r)
	}
	key, err2 := base64.StdEncoding.DecodeString(r.Key)
	if id, e := hex.DecodeString(r.ID); err != nil || err2 != nil || e != nil || r.T != "paired" || len(key) != 32 || len(id) != 16 {
		return "", errors.New("The other PC gave no usable answer. Update Phone Remote on both PCs.")
	}
	pk, err := s.p.Protect(key)
	if err != nil {
		return "", err
	}
	name := cleanLabel(r.PC)
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.find(r.ID) != nil {
		return "", errors.New("This PC is already in the list.")
	}
	for i, d := range s.cfg.Devices { // joined again: the newer one counts
		if d.Link != nil && d.Link.PCID == r.PCID {
			if d.session != nil {
				d.session.c.rw.Close()
			}
			s.cfg.Devices = append(s.cfg.Devices[:i:i], s.cfg.Devices[i+1:]...)
			break
		}
	}
	d := &device{ID: r.ID, Name: name, Key: pk, Added: time.Now(), Seen: time.Now(), Link: &link{PCID: r.PCID, Addr: addr}}
	s.cfg.Devices = append(s.cfg.Devices, d)
	s.placePC(d, side)
	return name, s.save()
}

func cleanLabel(n string) string {
	n = strings.TrimSpace(n)
	if r := []rune(n); len(r) > 40 {
		n = string(r[:40])
	}
	if n == "" {
		n = "PC"
	}
	return n
}

// placePC puts a PC at one side. Only one fits at each side. Call with the lock held.
func (s *server) placePC(d *device, side string) {
	if !strings.Contains("lrtb", side) || len(side) > 1 {
		side = ""
	}
	for _, o := range s.cfg.Devices {
		if o.Link != nil && side != "" && o.Link.Side == side {
			o.Link.Side = d.Link.Side // they change places
		}
	}
	d.Link.Side = side
	s.sortDesk()
}

func (s *server) setSide(id, side string) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	d := s.find(id)
	if d == nil || d.Link == nil {
		return errors.New("That PC is gone.")
	}
	s.placePC(d, side)
	return s.save()
}

// ---- staying connected ----

// linkLoop keeps a connection to every PC of this desk.
func (s *server) linkLoop() {
	busy := map[string]bool{}
	done := make(chan string, 64)
	for ; ; time.Sleep(time.Second) {
		for more := true; more; {
			select {
			case id := <-done:
				delete(busy, id)
			default:
				more = false
			}
		}
		if !s.p.Active() {
			continue
		}
		s.mu.Lock()
		for _, d := range s.cfg.Devices {
			if d.Link != nil && d.session == nil && !busy[d.ID] && time.Now().After(d.nextTry) {
				busy[d.ID] = true
				go func() {
					defer func() { done <- d.ID }()
					s.linkOnce(d)
				}()
			}
		}
		s.mu.Unlock()
	}
}

func (s *server) linkOnce(d *device) {
	s.mu.Lock()
	addr, pc := d.Link.Addr, d.Link.PCID
	key, err := s.p.Unprotect(d.Key)
	s.mu.Unlock()
	if err != nil {
		log.Println("link key:", err)
		s.linkSays(d, "Add this PC again.", time.Minute)
		return
	}
	var id [16]byte
	hex.Decode(id[:], []byte(d.ID))
	join := func(a string) (net.Conn, *secureConn, error) {
		rw, err := dialPC(a)
		if err != nil {
			return nil, nil, err
		}
		rw.SetDeadline(time.Now().Add(8 * time.Second))
		c, err := clientHandshake(rw, modeDevice, id, key)
		if err != nil {
			rw.Close()
		}
		return rw, c, err
	}
	rw, c, err := join(addr)
	if err != nil { // the router may have given it a new address
		if a := seek("PRMQ1"+pc, "PRMR1"+pc, s.port, 1200*time.Millisecond); a != "" && a != addr {
			if rw2, c2, err2 := join(a); err2 == nil {
				rw, c, err, addr = rw2, c2, nil, a
			}
		}
	}
	if err == errRefused {
		s.linkSays(d, "The other PC does not know this one any more. Remove it here and add it again.", 30*time.Second)
		return
	}
	if err != nil {
		s.linkSays(d, "", 4*time.Second)
		return
	}
	rw.SetDeadline(time.Time{})
	s.linked1(d, rw, c, addr)
}

func (s *server) linkSays(d *device, why string, wait time.Duration) {
	s.mu.Lock()
	d.trouble, d.nextTry = why, time.Now().Add(wait)
	s.mu.Unlock()
}

// linked1 runs one connection to another PC until it ends.
func (s *server) linked1(d *device, rw net.Conn, c *secureConn, addr string) {
	defer rw.Close()
	ses := &session{c: c, d: d, via: "Wi-Fi", enroll: make(chan bool, 1), locked: true}
	ses.files = newFileSide(s, ses)
	ses.files.next = ^uint32(0) // the one that joins counts odd
	defer ses.files.close()
	s.mu.Lock()
	if s.find(d.ID) != d {
		s.mu.Unlock()
		return
	}
	d.session, d.Seen, d.trouble = ses, time.Now(), ""
	d.Link.Addr = addr
	s.save()
	s.sortDesk()
	s.mu.Unlock()
	log.Println("connected to the PC", d.Name)
	quit := make(chan struct{})
	defer func() {
		close(quit)
		s.mu.Lock()
		if d.session == ses {
			d.session = nil
		}
		d.nextTry = time.Now().Add(time.Second)
		s.sortDesk()
		if v := ses.screen; v != nil {
			ses.screen = nil
			close(v.frames)
		}
		s.mu.Unlock()
		s.cross.back(ses, "", 0)
		s.broadcast()
		log.Println("disconnected from the PC", d.Name)
	}()
	c.send(map[string]any{"t": "caps", "ok": true})
	go func() {
		for {
			if c.send(map[string]string{"t": "ping"}) != nil {
				return
			}
			select {
			case <-quit:
				return
			case <-time.After(time.Second):
			}
		}
	}()
	idle := time.AfterFunc(6*time.Second, func() { rw.Close() }) // a dead link must give the mouse back soon
	defer idle.Stop()
	for {
		b, err := c.recv()
		if err != nil || len(b) == 0 {
			return
		}
		idle.Reset(6 * time.Second)
		if b[0] == 1 {
			ses.files.data(b)
			continue
		}
		if b[0] == 2 {
			s.toScreen(ses, b)
			continue
		}
		var m msg
		if json.Unmarshal(b, &m) != nil {
			var x fmsg
			if json.Unmarshal(b, &x) == nil && x.T == "f" {
				ses.files.handle(x)
			}
			continue
		}
		s.fromPC(ses, &m, b)
	}
}

// fromPC takes the few things that a controlled PC may say. It can never move this PC's mouse.
func (s *server) fromPC(ses *session, m *msg, raw []byte) {
	switch m.T {
	case "st":
		var st struct {
			Locked int
			Files  bool
			PC     string
			Desk2  bool
		}
		json.Unmarshal(raw, &st)
		s.mu.Lock()
		ses.canFiles, ses.canBrowse, ses.locked, ses.old = st.Files, st.Files, st.Locked == 1, !st.Desk2
		if n := cleanLabel(st.PC); st.PC != "" && n != ses.d.Name {
			ses.d.Name = n
			s.save()
		}
		s.sortDesk()
		s.mu.Unlock()
		if st.Locked == 1 {
			s.cross.back(ses, "", 0)
		}
		s.broadcast()
		go s.settleOffer()
	case "out":
		s.cross.back(ses, m.K, m.X)
	case "clip":
		s.takeClip(ses, m.S)
	case "view":
		s.toScreen(ses, raw)
	case "err":
		log.Println(ses.d.Name, "says:", short(m.S, 200))
	}
}

// ---- copied text goes along with the mouse ----

func clipMsg(t string) []byte {
	var b bytes.Buffer
	e := json.NewEncoder(&b)
	e.SetEscapeHTML(false)
	e.Encode(map[string]any{"t": "clip", "s": t, "k": "desk"})
	return b.Bytes()
}

// pushClip gives the text copied here to the other PC, unless it has it already.
func (s *server) pushClip(ses *session) {
	t, err := s.p.ClipShare()
	s.mu.Lock()
	same := t == ses.clip
	s.mu.Unlock()
	b := clipMsg(t)
	if err != nil || t == "" || same || len(b) > clipMax {
		return
	}
	s.mu.Lock()
	ses.clip = t
	s.mu.Unlock()
	ses.c.sendRaw(b)
}

func (s *server) takeClip(ses *session, t string) {
	s.mu.Lock()
	same := t == ses.clip
	ses.clip = t
	s.mu.Unlock()
	if t == "" || same {
		return
	}
	if err := s.p.ClipSet(t); err != nil {
		log.Println("clipboard:", err)
	}
}

// ---- the other PC's screen on this one ----

type screenFeed struct{ frames chan []byte }

func (s *server) pcSession(id string) (*session, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	d := s.find(id)
	if d == nil || d.Link == nil {
		return nil, errors.New("That PC is gone.")
	}
	if d.session == nil {
		return nil, errors.New(d.Name + " is not connected.")
	}
	return d.session, nil
}

// watch starts showing screen n of another PC. The pictures come in the returned feed until it is closed.
func (s *server) watch(ses *session, n int) *screenFeed {
	v := &screenFeed{make(chan []byte, 512)}
	s.mu.Lock()
	if o := ses.screen; o != nil {
		close(o.frames)
	}
	ses.screen = v
	s.mu.Unlock()
	ses.c.send(map[string]any{"t": "view", "ok": true, "x": n})
	return v
}

func (s *server) unwatch(ses *session, v *screenFeed) {
	s.mu.Lock()
	mine := ses.screen == v
	if mine {
		ses.screen = nil
		close(v.frames)
	}
	s.mu.Unlock()
	if mine {
		ses.c.send(map[string]any{"t": "view", "ok": false})
	}
}

func (s *server) toScreen(ses *session, b []byte) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if v := ses.screen; v != nil {
		select {
		case v.frames <- b:
		default: // the page stopped reading
			ses.screen = nil
			close(v.frames)
		}
	}
}

// screenInput passes on what was done in the window that shows the other PC.
func (s *server) screenInput(ses *session, body string) error {
	var l []msg
	if err := json.Unmarshal([]byte(body), &l); err != nil || len(l) > 500 {
		return errors.New("bad input")
	}
	for _, m := range l {
		switch m.T {
		case "at", "viewed", "kd", "dn", "up", "sc":
			ses.c.send(m)
		case "clip":
			s.pushClip(ses)
		case "clipget":
			ses.c.send(map[string]any{"t": "clipget", "k": "desk"})
		}
	}
	return nil
}

// ---- where the pointer goes ----

var across = map[string]string{"l": "r", "r": "l", "t": "b", "b": "t"}

// step moves a pointer over the screens. side tells over which outer edge it was pushed, and frac where along it.
func step(ms []image.Rectangle, at image.Point, dx, dy int) (to image.Point, side string, frac int) {
	if len(ms) == 0 {
		return at, "", 0
	}
	m := ms[0]
	for _, r := range ms {
		if at.In(r) {
			m = r
			break
		}
	}
	on := func(p image.Point) bool {
		for _, r := range ms {
			if p.In(r) {
				return true
			}
		}
		return false
	}
	want := at.Add(image.Pt(dx, dy))
	cx, cy := max(m.Min.X, min(m.Max.X-1, want.X)), max(m.Min.Y, min(m.Max.Y-1, want.Y))
	to = image.Pt(cx, cy)
	offX, offY := want.X != cx, want.Y != cy
	if !offX && !offY || on(want) {
		return want, "", 0
	}
	if offX && offY { // past a corner: slide along, or stay, because close buttons and the Start button are there
		for _, p := range []image.Point{{X: want.X, Y: cy}, {X: cx, Y: want.Y}} {
			if on(p) {
				return p, "", 0
			}
		}
		return to, "", 0
	}
	switch {
	case want.X < cx:
		side = "l"
	case want.X > cx:
		side = "r"
	case want.Y < cy:
		side = "t"
	default:
		side = "b"
	}
	for _, r := range ms { // another screen of this PC is further that way
		if side == "l" && r.Max.X <= m.Min.X || side == "r" && r.Min.X >= m.Max.X || side == "t" && r.Max.Y <= m.Min.Y || side == "b" && r.Min.Y >= m.Max.Y {
			return to, "", 0
		}
	}
	if side == "l" || side == "r" {
		frac = (cy - m.Min.Y) * 65535 / max(1, m.Dy()-1)
	} else {
		frac = (cx - m.Min.X) * 65535 / max(1, m.Dx()-1)
	}
	return to, side, frac
}

// enterAt is where a pointer comes in at an outer edge.
func enterAt(ms []image.Rectangle, side string, frac int) image.Point {
	if len(ms) == 0 {
		return image.Point{}
	}
	m := ms[0]
	for _, r := range ms {
		if side == "l" && r.Min.X < m.Min.X || side == "r" && r.Max.X > m.Max.X || side == "t" && r.Min.Y < m.Min.Y || side == "b" && r.Max.Y > m.Max.Y {
			m = r
		}
	}
	return edgeOf(m, side, frac)
}

func edgeOf(m image.Rectangle, side string, frac int) image.Point {
	frac = max(0, min(65535, frac))
	p := image.Pt(m.Min.X+(frac*(m.Dx()-1)+32767)/65535, m.Min.Y+(frac*(m.Dy()-1)+32767)/65535)
	switch side {
	case "l":
		p.X = m.Min.X + 1
	case "r":
		p.X = m.Max.X - 2
	case "t":
		p.Y = m.Min.Y + 1
	case "b":
		p.Y = m.Max.Y - 2
	default:
		p = image.Pt((m.Min.X+m.Max.X)/2, (m.Min.Y+m.Max.Y)/2)
	}
	return p
}
