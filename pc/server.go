package main

import (
	"crypto/rand"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"image"
	"io"
	"log"
	"net"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"sync/atomic"
	"time"
)

const (
	defaultPort = 47815
	pairTTL     = 5 * time.Minute
)

// A PC locked for longer than this asks for the fingerprint again.
var quickLimit = time.Hour

// platform is everything that touches the operating system.
type platform interface {
	desk
	Move(dx, dy int)
	Button(b string, down bool)
	Scroll(dx, dy int)
	Laser(on bool)
	Text(s string)
	Key(name string, mods []string) error
	Hold(key string, down bool) // one key, as a keyboard sends it
	PadDriver() bool            // the driver for a real game controller is there
	NewPad() (padDevice, error) // plugs in a controller
	Open(query string) (string, error)
	RunSetup(path string) error // installs a checked update; setup ends this program
	Launch(target string) error // a checked website, file or folder
	Lock() error
	Power(action string) error
	Active() bool // false while another Windows user has the screen
	Locked() int  // 1 locked, 0 unlocked, -1 unknown
	UnlockReady() bool
	// Unlock hands the account and password to the Windows sign-in screen.
	// onWait runs when the sign-in screen has not picked the request up yet.
	Unlock(user string, password []byte, onWait func()) error
	AskPassword() (user string, password []byte, err error)
	Protect(b []byte) ([]byte, error)
	Unprotect(b []byte) ([]byte, error)
	BluetoothAddr() string
	Places() []fentry            // where browsing starts
	Notify(text string)          // a short message near the clock
	Monitors() []image.Rectangle // every screen, in pixels
	Cursor() image.Point
	Place(x, y int)                      // moves the pointer to a pixel
	RawKey(vk, scan int, ext, down bool) // one key, as another PC's keyboard sent it
	Watch(on bool)                       // follow this PC's own mouse and keyboard
	OpenPage()                           // shows the settings page
	SaveDir() string                     // where files from the phone go
	AdminWindows() string                // control of administrator windows: missing, off, starting, on
	SetAdminWindows(on bool) error
	LockInput() string // the phone's mouse on the lock screen: missing, off, on
	SetLockInput(on bool) error
	Discoverable(d time.Duration) // lets a phone find this PC over Bluetooth for a while
}

type device struct {
	ID      string    `json:"id"`
	Name    string    `json:"name"`
	Key     []byte    `json:"key"` // protected for this Windows user
	Added   time.Time `json:"added"`
	Seen    time.Time `json:"seen"`
	User    string    `json:"user,omitempty"`
	Sealed  []byte    `json:"sealed,omitempty"` // password, sealed with a secret only the phone holds
	Sync    []string  `json:"sync,omitempty"`   // folders this phone may sync, also while the PC is locked
	BT      string    `json:"bt,omitempty"`     // the phone's Bluetooth address, seen when it connected
	Away    bool      `json:"away,omitempty"`   // lock the PC when this phone leaves
	PC      bool      `json:"pc,omitempty"`     // a PC that may control this one
	Link    *link     `json:"link,omitempty"`   // a PC that this one controls
	trouble string    // why a link is down; these two are guarded by server.mu
	nextTry time.Time
	away    awayState
	owner   string // Windows user, only in the sign-in service
	session *session
	quick   []byte // password sealed with the pass the phone got at the last unlock; never written to disk
}

type config struct {
	PCID    string       `json:"pcId"`
	Devices []*device    `json:"devices"`
	Relay   *relayConfig `json:"relay,omitempty"`
	Theme   string       `json:"theme,omitempty"` // of the settings page: dark, light, or as Windows

	NoUpdates bool   `json:"noUpdates,omitempty"` // do not look for new versions
	Told      string `json:"told,omitempty"`      // the version last announced near the clock
}

type session struct {
	c      *secureConn
	d      *device
	via    string
	enroll chan bool
	files  *fileSide
	pad    *pad

	view   *view     // used only where messages are read
	viewed bool      // the PC was told
	desk   chan *msg // waiting requests about the desktop

	rest     bool // only waits for notifications, in the background; these four are guarded by server.mu
	notes    bool
	noted    int64
	noteFrom time.Time

	guest *guest // set when the other side is a PC that controls this one

	// The rest is for a PC that this one controls. Guarded by server.mu, apart from told.
	locked, old bool   // locked now; a version without this
	clip        string // the text both have
	screen      *screenFeed
	told        atomic.Bool

	canFiles, canBrowse bool // told by the phone; guarded by server.mu
}

type server struct {
	p    platform
	path string
	port int
	name string

	mu         sync.Mutex
	cfg        config
	code       string
	codeEnds   time.Time
	codeBad    int
	paired     string
	unlockMu   sync.Mutex
	handling   chan struct{}
	netState   string // empty while listening
	lockedAt   time.Time
	relayState string // empty while internet mode is off or paused
	changed    func() // runs after the settings were saved
	signin     string // state of sign-in after a restart, for the settings page

	owners map[string]signinRecord // only in the sign-in service
	linked map[string]bool

	fmu    sync.Mutex
	moves  []*move
	moveID int

	pageSeen  time.Time       // the settings page asked for news; guarded by fmu
	pageHas   map[string]bool // failed files it still holds
	pageAgain map[string]bool // files it should send again

	upd updater // guarded by mu

	offer   offer // files picked in the right-click menu; guarded by mu
	offerMu sync.Mutex

	cross crossing
}

func newServer(p platform, dir string, port int) (*server, error) {
	s := &server{p: p, path: filepath.Join(dir, "config.json"), port: port, handling: make(chan struct{}, 8)}
	s.cross.init(s)
	s.name, _ = os.Hostname()
	b, err := os.ReadFile(s.path)
	if err == nil {
		if err = json.Unmarshal(b, &s.cfg); err != nil {
			return nil, err
		}
	} else if !os.IsNotExist(err) {
		return nil, err
	}
	if s.cfg.PCID == "" {
		s.cfg.PCID = hex.EncodeToString(randBytes(16))
		if err := s.save(); err != nil {
			return nil, err
		}
	}
	go s.watchLock()
	go s.watchAway()
	go s.watchNotes()
	go s.cross.tend()
	return s, nil
}

func (s *server) save() error {
	if s.path == "" {
		return nil
	}
	if s.changed != nil {
		defer s.changed()
	}
	b, err := json.MarshalIndent(s.cfg, "", " ")
	if err != nil {
		return err
	}
	if err := os.WriteFile(s.path+".tmp", b, 0600); err != nil {
		return err
	}
	return os.Rename(s.path+".tmp", s.path)
}

func (s *server) find(id string) *device {
	for _, d := range s.cfg.Devices {
		if d.ID == id {
			return d
		}
	}
	return nil
}

const alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789" // 32 symbols, no I O 0 1

func (s *server) newCode() (string, time.Time) {
	b := make([]byte, 20)
	rand.Read(b)
	for i := range b {
		b[i] = alphabet[b[i]&31]
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	s.code, s.codeEnds, s.codeBad, s.paired = string(b), time.Now().Add(pairTTL), 0, ""
	return s.code, s.codeEnds
}

func (s *server) lookup(via string, mode byte, id [16]byte) []byte {
	s.mu.Lock()
	defer s.mu.Unlock()
	if mode == modePair && via == viaInternet {
		return nil // a new phone can only be added nearby
	}
	if mode == modePair {
		if s.code == "" || time.Now().After(s.codeEnds) || s.codeBad >= 10 {
			return nil
		}
		s.codeBad++ // refunded by ending the code when pairing succeeds
		return pairKey(s.code)
	}
	if d := s.find(hex.EncodeToString(id[:])); mode == modeDevice && d != nil && d.Link == nil && !(d.PC && via != "Wi-Fi") { // a PC that this one controls never gets in with that key
		k, err := s.p.Unprotect(d.Key)
		if err != nil {
			log.Println("device key:", err)
			return nil
		}
		return k
	}
	return nil
}

func (s *server) serve(rw io.ReadWriteCloser, via string) {
	defer rw.Close()
	defer func() {
		if e := recover(); e != nil {
			log.Println("session error:", e)
		}
	}()
	select {
	case s.handling <- struct{}{}:
	default:
		return // too many half-open connections
	}
	t := time.AfterFunc(10*time.Second, func() { rw.Close() })
	c, mode, id, err := serverHandshake(rw, func(m byte, id [16]byte) []byte { return s.lookup(via, m, id) })
	<-s.handling
	if err != nil {
		t.Stop()
		log.Println("refused", via, "connection:", err)
		return
	}
	if mode == modePair {
		s.pair(c)
		t.Stop()
		return
	}
	t.Stop()
	s.mu.Lock()
	d := s.find(hex.EncodeToString(id[:]))
	if d == nil {
		s.mu.Unlock()
		return
	}
	ses := &session{c: c, d: d, via: via, enroll: make(chan bool, 1), desk: make(chan *msg, 32)}
	defer close(ses.desk)
	defer s.startView(ses, false, 0)
	go func() {
		for m := range ses.desk {
			s.desk(ses, m)
		}
	}()
	ses.files = newFileSide(s, ses)
	defer ses.files.close()
	ses.pad = &pad{p: s.p}
	defer ses.pad.close()
	if d.PC {
		ses.guest = &guest{s: s, keys: map[int][3]int{}, buttons: map[string]bool{}}
		defer ses.guest.leave()
	}
	if d.session != nil {
		d.session.c.rw.Close()
	}
	d.session, d.Seen = ses, time.Now()
	if p, ok := rw.(interface{ Peer() string }); ok && p.Peer() != "" {
		d.BT = p.Peer()
	}
	s.save()
	s.mu.Unlock()
	log.Println("connected:", d.Name, "over", via)
	defer func() {
		s.mu.Lock()
		if d.session == ses {
			d.session = nil
			s.p.Laser(false)
		}
		s.mu.Unlock()
		log.Println("disconnected:", d.Name)
	}()
	s.sendState(ses)
	// The phone pings every 5 s, so silence means the link is gone.
	idle := time.AfterFunc(20*time.Second, func() { rw.Close() })
	defer idle.Stop()
	resting := false
	for {
		b, err := c.recv()
		if err != nil {
			return
		}
		wait := 20 * time.Second
		if resting {
			wait = 20 * time.Minute // the phone sleeps in between
		}
		idle.Reset(wait)
		if len(b) > 0 && b[0] == 1 {
			ses.files.data(b)
			continue
		}
		var m msg
		if json.Unmarshal(b, &m) != nil {
			var x fmsg // here "s" is a number
			if json.Unmarshal(b, &x) != nil || x.T != "f" {
				return
			}
			ses.files.handle(x)
			continue
		}
		if m.T == "rest" && !resting && s.owners == nil && ses.guest == nil {
			resting = true
			s.mu.Lock()
			ses.rest = true
			s.mu.Unlock()
			idle.Reset(20 * time.Minute)
			go func() {
				for ses.c.send(map[string]any{"t": "pong"}) == nil { // tells the phone that the link is alive
					time.Sleep(4 * time.Minute)
				}
			}()
			continue
		}
		s.handle(ses, &m)
	}
}

func (s *server) pair(c *secureConn) {
	b, err := c.recv()
	var m msg
	if err != nil || json.Unmarshal(b, &m) != nil || m.T != "pair" {
		return
	}
	key := randBytes(32)
	pk, err := s.p.Protect(key)
	if err != nil {
		log.Println("protect:", err)
		return
	}
	name := strings.TrimSpace(m.S)
	if r := []rune(name); len(r) > 40 {
		name = string(r[:40])
	}
	if name == "" {
		name = "Phone"
	}
	s.mu.Lock()
	if s.code == "" { // another phone used it first
		s.mu.Unlock()
		return
	}
	s.code = ""
	d := &device{ID: hex.EncodeToString(randBytes(16)), Name: name, PC: m.K == "pc", Key: pk, Added: time.Now(), Seen: time.Now()}
	s.cfg.Devices = append(s.cfg.Devices, d)
	s.paired = name
	err = s.save()
	s.mu.Unlock()
	if err != nil {
		log.Println("save:", err)
		return
	}
	c.send(map[string]any{"t": "paired", "id": d.ID, "key": base64.StdEncoding.EncodeToString(key), "pc": s.name, "pcId": s.cfg.PCID})
	c.recv() // wait for the phone to close, so the reply is not cut off
	log.Println("paired with", name)
}

type msg struct {
	T string   `json:"t"`
	X int      `json:"x"`
	Y int      `json:"y"`
	B string   `json:"b,omitempty"`
	S string   `json:"s,omitempty"`
	K string   `json:"k,omitempty"`
	M []string `json:"m,omitempty"`
	O bool     `json:"ok"`
	V []int    `json:"v,omitempty"`
}

// target checks a website, or a file or folder on one of this PC's drives. Network paths are refused,
// because opening one hands the Windows sign-in to whoever owns the address.
func target(q string) (string, error) {
	q = strings.TrimSpace(strings.Trim(strings.TrimSpace(q), `"`))
	if u, err := url.Parse(q); err == nil && (u.Scheme == "https" || u.Scheme == "http") && u.Host != "" && u.User == nil {
		return u.String(), nil
	}
	if len(q) > 2 && (q[0]|32) >= 'a' && (q[0]|32) <= 'z' && q[1] == ':' && (q[2] == '\\' || q[2] == '/') && !strings.ContainsAny(q[2:], ":*?\"<>|\x00\r\n") {
		return strings.ReplaceAll(q, "/", `\`), nil
	}
	return "", errors.New("Use a website address, or a full path such as C:\\Work\\Report.xlsx.")
}

func clamp(v, m int) int { return max(-m, min(m, v)) }

func (s *server) handle(ses *session, m *msg) {
	reply := func(what string, err error) {
		if err != nil {
			ses.c.send(map[string]any{"t": "err", "s": err.Error()})
		} else if what != "" {
			ses.c.send(map[string]any{"t": "note", "s": what})
		}
	}
	if !s.mayTouch(ses, m) {
		return
	}
	if s.fromDesk(ses, m) {
		return
	}
	switch m.T {
	case "mv", "cl", "dn", "up", "sc", "tx", "ky":
		if s.owners == nil && ses.guest == nil && s.cross.phone(m) {
			return
		}
	}
	switch m.T {
	case "hop": // the phone takes the mouse to another PC of this desk
		if s.owners == nil && ses.guest == nil {
			reply("", s.cross.hop(m.S))
		}
	case "mv":
		s.p.Move(clamp(m.X, 4000), clamp(m.Y, 4000))
	case "cl":
		s.p.Button(m.B, true)
		s.p.Button(m.B, false)
	case "dn":
		s.p.Button(m.B, true)
	case "up":
		s.p.Button(m.B, false)
	case "sc":
		s.p.Scroll(clamp(m.X, 2400), clamp(m.Y, 2400))
	case "gp":
		if s.owners == nil { // not at the sign-in screen
			reply("", ses.pad.set(m.S, m.K == "x", m.B == "arrows", m.V))
		}
	case "laser":
		s.p.Laser(m.O)
	case "tx":
		s.p.Text(m.S)
	case "ky":
		if err := s.p.Key(m.K, m.M); err != nil {
			reply("", err)
		}
	case "open":
		n, err := s.p.Open(m.S)
		reply("Opening "+n, err)
	case "go": // a website, file or folder from one of the user's own commands
		t, err := target(m.S)
		if err == nil && s.p.Locked() == 1 {
			err = errors.New("Unlock the PC first.")
		}
		if err == nil {
			err = s.p.Launch(t)
		}
		reply("", err)
	case "clip", "clipget", "vol", "mute", "win", "info":
		select {
		case ses.desk <- m: // done one after the other, beside the mouse
		default:
		}
	case "notes":
		go s.startNotes(ses, m.O, m.S)
	case "view":
		s.startView(ses, m.O, m.X)
	case "viewed":
		if ses.view != nil {
			select {
			case ses.view.ack <- struct{}{}:
			default:
			}
		}
	case "at":
		s.point(ses, m)
	case "lock":
		reply("", s.p.Lock())
	case "pow":
		reply("", s.p.Power(m.S))
	case "ping":
		ses.c.send(map[string]any{"t": "pong"})
	case "st":
		s.sendState(ses)
	case "caps":
		s.mu.Lock()
		ses.canFiles, ses.canBrowse = true, m.O
		s.mu.Unlock()
		go s.settleOffer()
	case "enrolled":
		select {
		case ses.enroll <- m.O:
		default:
		}
	case "unlock":
		go s.unlock(ses, m.S, false)
	case "quick":
		go s.unlock(ses, m.S, true)
	}
}

// mayTouch keeps the lock screen to phones nearby: another PC, or a phone far away, can do nothing there.
func (s *server) mayTouch(ses *session, m *msg) bool {
	switch m.T {
	case "mv", "cl", "dn", "up", "sc", "tx", "ky", "kd", "gp":
	default:
		return true
	}
	if ses.guest == nil && ses.via != viaInternet || s.owners != nil || s.p.Locked() != 1 {
		return true
	}
	if ses.guest == nil && (m.T == "cl" || m.T == "tx" || m.T == "ky") {
		ses.c.send(map[string]any{"t": "err", "s": "The PC is locked. From far away, tap Unlock and use your fingerprint."})
	}
	return false
}

func (s *server) sendState(ses *session) {
	s.mu.Lock()
	en := len(ses.d.Sealed) > 0
	relay := s.relayOf(ses.d)
	if ses.d.PC {
		relay = nil
	}
	s.mu.Unlock()
	pcs, at := s.deskList()
	if ses.d.PC {
		pcs, at = nil, ""
	}
	ses.c.send(map[string]any{"t": "st", "locked": s.p.Locked(), "unlock": en, "ready": s.p.UnlockReady(), "pc": s.name, "via": ses.via, "bt": s.p.BluetoothAddr(), "ips": localIPs(), "relay": relay, "go": s.owners == nil, "desk2": s.owners == nil, "lockin": s.owners == nil && ses.via != viaInternet && s.p.LockInput() == "on", "pcs": pcs, "at": at, "desk": s.owners == nil, "notes": s.owners == nil, "screen": s.owners == nil && ses.via != viaInternet, "macs": macs(), "peek": s.owners == nil && ses.via != viaInternet, "pad": map[bool]string{true: "x", false: "k"}[s.p.PadDriver()], "files": s.owners == nil && ses.via != viaInternet})
}

func (s *server) watchLock() {
	last := -2
	for ; ; time.Sleep(time.Second) {
		l := s.p.Locked()
		s.trackLock(l)
		if l != last {
			last = l
			s.broadcast()
		}
	}
}

func (s *server) broadcast() {
	s.mu.Lock()
	var all []*session
	for _, d := range s.cfg.Devices {
		if d.session != nil && d.Link == nil {
			all = append(all, d.session)
		}
	}
	s.mu.Unlock()
	for _, x := range all {
		go s.sendState(x)
	}
}

// trackLock notes when the PC was locked and ends every quick pass once the limit is over.
// Wall clock time is used so that hours asleep count too.
func (s *server) trackLock(l int) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if l != 1 {
		s.lockedAt = time.Time{}
		return
	}
	if s.lockedAt.IsZero() {
		s.lockedAt = time.Now().Round(0)
	}
	if time.Since(s.lockedAt) > quickLimit {
		for _, d := range s.cfg.Devices {
			d.quick = nil
		}
	}
}

func wipe(b []byte) {
	for i := range b {
		b[i] = 0
	}
}

// unlock takes either the fingerprint-protected key or, for quick, the pass from the last unlock.
func (s *server) unlock(ses *session, secret string, quick bool) {
	res := func(e string) {
		ses.c.send(map[string]any{"t": "unlock", "ok": e == "", "s": e})
	}
	if !s.unlockMu.TryLock() {
		return
	}
	defer s.unlockMu.Unlock()
	if s.p.Locked() == 0 {
		res("")
		return
	}
	s.mu.Lock()
	user, sealed := ses.d.User, ses.d.Sealed
	s.mu.Unlock()
	if quick {
		s.trackLock(s.p.Locked())
		s.mu.Lock()
		sealed = ses.d.quick
		s.mu.Unlock()
	}
	finger := func() { ses.c.send(map[string]any{"t": "unlock", "ok": false, "need": "finger"}) }
	if quick && (len(sealed) == 0 || ses.via == viaInternet || s.owners != nil) { // always needed from far away and after a restart
		finger()
		return
	}
	if len(sealed) == 0 {
		res("Fingerprint unlock is not set up. On the PC, open Phone Remote and choose Set up unlock.")
		return
	}
	k, err := base64.StdEncoding.DecodeString(secret)
	if err != nil || len(k) != 32 {
		res("The phone sent an unusable unlock key. Set up unlock again on the PC.")
		return
	}
	pw, err := open(k, sealed, ses.d.ID)
	wipe(k)
	if err != nil && quick {
		finger()
		return
	}
	if err != nil {
		res("The unlock key does not match. Set up unlock again on the PC.")
		return
	}
	defer wipe(pw)
	err = s.p.Unlock(user, pw, func() { ses.c.send(map[string]any{"t": "unlockWait"}) })
	if err != nil {
		log.Println("unlock:", err)
		res(err.Error())
		return
	}
	pass := randBytes(32) // a new pass every time; the PC keeps only what it opens
	next := seal(pass, pw, ses.d.ID)
	s.mu.Lock()
	if len(ses.d.Sealed) > 0 { // not switched off meanwhile
		ses.d.quick = next
	}
	s.lockedAt = time.Time{}
	s.mu.Unlock()
	ses.c.send(map[string]any{"t": "pass", "s": base64.StdEncoding.EncodeToString(pass)})
	wipe(pass)
	log.Println("unlocked by", ses.d.Name)
	res("")
}

func seal(key, p []byte, id string) []byte {
	n := randBytes(12)
	return gcm(key).Seal(n, n, p, []byte(id))
}

func open(key, b []byte, id string) ([]byte, error) {
	if len(b) < 28 {
		return nil, errors.New("short")
	}
	return gcm(key).Open(nil, b[:12], b[12:], []byte(id))
}

// setupUnlock seals the Windows password with a random secret, gives that secret to the
// phone (which stores it behind the fingerprint sensor) and then forgets it.
func (s *server) setupUnlock(id string) error {
	s.mu.Lock()
	d := s.find(id)
	var ses *session
	if d != nil {
		ses = d.session
	}
	s.mu.Unlock()
	if ses == nil {
		return errors.New("Open the app on the phone and wait until it shows Connected, then try again.")
	}
	if d.PC || d.Link != nil {
		return errors.New("Only a phone can unlock this PC.")
	}
	if !s.p.UnlockReady() {
		return errors.New("The sign-in screen part is not installed. Run the installer again and keep \"Fingerprint unlock\" ticked.")
	}
	user, pw, err := s.p.AskPassword()
	if err != nil {
		return err
	}
	defer wipe(pw)
	s.mu.Lock() // the phone may have reconnected while the password was typed
	ses = d.session
	s.mu.Unlock()
	if ses == nil {
		return errors.New("The phone disconnected. Open the app on it and try again.")
	}
	key := randBytes(32)
	defer wipe(key)
	sealed := seal(key, pw, id)
	select {
	case <-ses.enroll:
	default:
	}
	if err := ses.c.send(map[string]any{"t": "enroll", "s": base64.StdEncoding.EncodeToString(key)}); err != nil {
		return errors.New("The phone disconnected. Try again.")
	}
	select {
	case ok := <-ses.enroll:
		if !ok {
			return errors.New("The fingerprint was not confirmed on the phone.")
		}
	case <-time.After(60 * time.Second):
		return errors.New("The phone did not answer in time. Try again and touch the fingerprint sensor when the phone asks.")
	}
	s.mu.Lock()
	d.User, d.Sealed, d.quick = user, sealed, nil
	err = s.save()
	s.mu.Unlock()
	s.sendState(ses)
	return err
}

func (s *server) clearUnlock(id string) error {
	s.mu.Lock()
	d := s.find(id)
	if d == nil {
		s.mu.Unlock()
		return errors.New("Phone not found.")
	}
	d.User, d.Sealed, d.quick = "", nil, nil
	err := s.save()
	s.mu.Unlock()
	s.broadcast()
	return err
}

func (s *server) remove(id string) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	for i, d := range s.cfg.Devices {
		if d.ID == id {
			s.cfg.Devices = append(s.cfg.Devices[:i], s.cfg.Devices[i+1:]...)
			if d.session != nil {
				d.session.c.rw.Close()
			}
			s.sortDesk()
			return s.save()
		}
	}
	return errors.New("Phone not found.")
}

// listen holds the network port only while this Windows user has the screen, so that with
// two people signed in the phone always reaches the one who is using the PC.
func (s *server) listen() {
	var l net.Listener
	var u *net.UDPConn
	was := false
	for ; ; time.Sleep(time.Second) {
		active := s.p.Active()
		if !active && was {
			if l != nil {
				l.Close()
			}
			if u != nil {
				u.Close()
			}
			l, u = nil, nil
			s.dropAll()
			s.setNet("paused, another Windows user has the screen")
			log.Println("paused")
		}
		was = active
		if !active || l != nil {
			continue
		}
		n, err := net.Listen("tcp4", net.JoinHostPort("", itoa(s.port)))
		if err != nil {
			if s.setNet("port " + itoa(s.port) + " is used by another program or user") {
				log.Println("listen:", err)
			}
			continue
		}
		l = n
		s.setNet("")
		go func() {
			for {
				c, err := n.Accept()
				if errors.Is(err, net.ErrClosed) {
					return
				}
				if err != nil {
					time.Sleep(time.Second)
					continue
				}
				c.(*net.TCPConn).SetNoDelay(true)
				go s.serve(c, "Wi-Fi")
			}
		}()
		if u, err = net.ListenUDP("udp4", &net.UDPAddr{Port: s.port}); err != nil {
			log.Println("discovery:", err)
			u = nil
		} else {
			go s.discovery(u)
		}
	}
}

func (s *server) setNet(v string) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	changed := s.netState != v
	s.netState = v
	return changed
}

func (s *server) dropAll() {
	s.mu.Lock()
	defer s.mu.Unlock()
	for _, d := range s.cfg.Devices {
		if d.session != nil {
			d.session.c.rw.Close()
		}
	}
}

// discovery lets a paired phone find the PC again after the router gives it a new address.
func (s *server) discovery(u *net.UDPConn) {
	b := make([]byte, 128)
	for {
		n, a, err := u.ReadFromUDP(b)
		if errors.Is(err, net.ErrClosed) {
			return
		}
		if err != nil {
			time.Sleep(time.Second)
			continue
		}
		q := string(b[:n])
		if strings.HasPrefix(q, "PRMQ2") && s.showsCode(q[5:]) {
			u.WriteToUDP([]byte("PRMR2"+q[5:]), a)
		}
		if strings.HasPrefix(q, "PRMQ1") && s.knowsPC(q[5:]) {
			u.WriteToUDP([]byte("PRMR1"+q[5:]), a)
		}
	}
}

func localIPs() []string {
	first := ""
	if c, err := net.Dial("udp4", "192.0.2.1:9"); err == nil { // picks a route, sends nothing
		first = c.LocalAddr().(*net.UDPAddr).IP.String()
		c.Close()
	}
	out := []string{}
	if first != "" {
		out = append(out, first)
	}
	ifs, _ := net.Interfaces()
	for _, i := range ifs {
		n := strings.ToLower(i.Name)
		if i.Flags&net.FlagUp == 0 || i.Flags&net.FlagLoopback != 0 || strings.Contains(n, "vethernet") || strings.Contains(n, "virtualbox") || strings.Contains(n, "vmware") {
			continue
		}
		as, _ := i.Addrs()
		for _, a := range as {
			if ip, ok := a.(*net.IPNet); ok && ip.IP.To4() != nil && ip.IP.IsPrivate() && ip.IP.String() != first {
				out = append(out, ip.IP.String())
			}
		}
	}
	if len(out) > 4 {
		out = out[:4]
	}
	return out
}
