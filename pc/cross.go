package main

// The mouse and keyboard of this PC, or a phone connected to it, working on another PC of the desk.
import (
	"image"
	"log"
	"sync"
	"sync/atomic"
	"time"
)

type crossing struct {
	s     *server
	sides atomic.Pointer[map[string]*session] // the PCs that can be entered now, by side
	guest atomic.Int32                        // another PC has its pointer here

	mu     sync.Mutex
	on     *session // nil while the pointer is on this PC
	side   string
	from   image.Point   // where it left
	q      chan any      // to the other PC, in order
	local  map[int]bool  // keys that went down while the pointer was here; they also end here
	far    map[int][]any // keys held on the other PC
	button int           // mouse buttons held on this PC before crossing
	mods   map[string]bool
}

func (c *crossing) init(s *server) {
	c.s, c.local, c.far = s, map[int]bool{}, map[int][]any{}
	c.sides.Store(&map[string]*session{})
}

// sortDesk lists the PCs that can be entered. Call with server.mu held.
func (s *server) sortDesk() {
	m := map[string]*session{}
	for _, d := range s.cfg.Devices {
		if d.Link != nil && d.session != nil && d.Link.Side != "" && !d.session.locked && !d.session.old {
			m[d.Link.Side] = d.session
		}
	}
	s.cross.sides.Store(&m)
	s.p.Watch(s.cross.linksUp())
}

// linksUp tells if the mouse and keyboard have to be followed. Call with server.mu held.
func (c *crossing) linksUp() bool {
	for _, d := range c.s.cfg.Devices {
		if d.Link != nil && d.session != nil {
			return true
		}
	}
	return false
}

func (c *crossing) away() *session {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.on
}

// enter takes the pointer to another PC. side is where that PC stands, or empty when it was chosen by name.
func (c *crossing) enter(ses *session, side string, frac int, at image.Point) bool {
	c.mu.Lock()
	if c.on != nil {
		c.mu.Unlock()
		return false
	}
	c.on, c.side, c.from = ses, side, at
	c.q = make(chan any, 2048)
	q := c.q
	in := map[string]any{"t": "in", "k": across[side], "x": frac}
	if side == "" {
		in["k"] = ""
	}
	q <- in
	c.mu.Unlock()
	go c.pump(ses, q)
	go func() {
		c.s.pushClip(ses)
		if !ses.told.Swap(true) {
			c.s.p.Notify("The mouse and keyboard now work on " + ses.d.Name + ". Push the pointer back over the same edge to return, or press Ctrl+Alt+Backspace.")
		}
		c.s.broadcast()
	}()
	return true
}

type moved struct{ x, y int }

// pump sends in order. Moves that wait together go as one, so a slow network does not fall behind.
func (c *crossing) pump(ses *session, q chan any) {
	var next any
	for {
		v := next
		next = nil
		if v == nil {
			var ok bool
			if v, ok = <-q; !ok {
				return
			}
		}
		if m, ok := v.(moved); ok {
			for more := true; more; {
				select {
				case n, open := <-q:
					if o, is := n.(moved); is {
						m.x, m.y = m.x+o.x, m.y+o.y
						continue
					}
					if open {
						next = n
					}
					more = false
				default:
					more = false
				}
			}
			v = map[string]any{"t": "mv", "x": m.x, "y": m.y}
		}
		if ses.c.send(v) != nil {
			ses.c.rw.Close()
			c.back(ses, "", 0)
			return
		}
	}
}

// put hands one thing to pump. Call with mu held.
func (c *crossing) put(v any) {
	select {
	case c.q <- v:
	default: // the other PC takes nothing any more
		go c.back(c.on, "", 0)
	}
}

// back brings the pointer home. side and frac are set when it was pushed back over the edge.
func (c *crossing) back(ses *session, side string, frac int) {
	c.mu.Lock()
	if c.on == nil || c.on != ses {
		c.mu.Unlock()
		return
	}
	for _, v := range c.far {
		c.put(up(v))
	}
	c.put(map[string]any{"t": "leave"})
	clear(c.far)
	close(c.q)
	c.q, c.on = nil, nil
	home, from := c.side, c.from
	c.mu.Unlock()
	if side != "" && home != "" {
		m := image.Rectangle{}
		for _, r := range c.s.p.Monitors() {
			if from.In(r) {
				m = r
			}
		}
		if !m.Empty() {
			p := edgeOf(m, home, frac)
			c.s.p.Place(p.X, p.Y)
		}
	}
	go func() {
		ses.c.send(map[string]any{"t": "clipget", "k": "desk"})
		c.s.broadcast()
	}()
}

func up(v []any) map[string]any {
	return map[string]any{"t": "kd", "x": v[0], "y": v[1], "b": v[2], "ok": false}
}

// edge looks if a move takes the pointer over an edge where another PC stands.
func (c *crossing) edge(dx, dy int) bool {
	sides := *c.sides.Load()
	if len(sides) == 0 || c.guest.Load() > 0 {
		return false
	}
	at := c.s.p.Cursor()
	to, side, frac := step(c.s.p.Monitors(), at, dx, dy)
	ses := sides[side]
	return side != "" && ses != nil && c.enter(ses, side, frac, to)
}

// ---- this PC's own mouse and keyboard; each answers true when this PC should not see it ----

func (c *crossing) mouseMove(dx, dy int) bool {
	c.mu.Lock()
	if c.on != nil {
		c.put(moved{dx, dy})
		c.mu.Unlock()
		return true
	}
	held := c.button
	c.mu.Unlock()
	return held == 0 && c.edge(dx, dy)
}

func (c *crossing) mouseButton(b string, down bool) bool {
	c.mu.Lock()
	defer c.mu.Unlock()
	bit := map[string]int{"l": 1, "r": 2, "m": 4, "x1": 8, "x2": 16}[b]
	if c.on == nil || !down && c.button&bit != 0 {
		if down {
			c.button |= bit
		} else {
			c.button &^= bit
		}
		return false
	}
	c.put(map[string]any{"t": map[bool]string{true: "dn", false: "up"}[down], "b": b})
	return true
}

func (c *crossing) mouseWheel(dx, dy int) bool {
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.on == nil {
		return false
	}
	c.put(map[string]any{"t": "sc", "x": dx, "y": dy})
	return true
}

func (c *crossing) key(vk, scan int, ext, down bool) bool {
	c.mu.Lock()
	defer c.mu.Unlock()
	id := vk
	if c.on == nil || c.local[id] {
		if down {
			c.local[id] = true
		} else {
			delete(c.local, id)
		}
		return false
	}
	_, ctrl := first(c.far, 0xA2, 0xA3, 0x11)
	_, alt := first(c.far, 0xA4, 0xA5, 0x12)
	if down && ctrl && alt && (vk == 0x08 || vk == 0x2E) { // Backspace returns; Ctrl+Alt+Del always belongs to this PC
		go c.back(c.on, "", 0)
		return vk == 0x08
	}
	b := ""
	if ext {
		b = "e"
	}
	v := []any{vk, scan, b}
	if down {
		c.far[id] = v
		c.put(map[string]any{"t": "kd", "x": vk, "y": scan, "b": b, "ok": true})
	} else {
		delete(c.far, id)
		c.put(up(v))
	}
	return true
}

func first(m map[int][]any, ks ...int) (int, bool) {
	for _, k := range ks {
		if m[k] != nil {
			return k, true
		}
	}
	return 0, false
}

// tend gives the mouse back when this PC is locked or another user takes the screen.
func (c *crossing) tend() {
	for ; ; time.Sleep(500 * time.Millisecond) {
		if ses := c.away(); ses != nil && (c.s.p.Locked() == 1 || !c.s.p.Active()) {
			c.back(ses, "", 0)
		}
	}
}

// ---- a phone connected to this PC ----

// phone passes a phone's message on while the pointer is on another PC.
func (c *crossing) phone(m *msg) bool {
	c.mu.Lock()
	if c.on == nil {
		c.mu.Unlock()
		return m.T == "mv" && c.edge(clamp(m.X, 4000), clamp(m.Y, 4000))
	}
	defer c.mu.Unlock()
	switch m.T {
	case "mv":
		c.put(moved{clamp(m.X, 4000), clamp(m.Y, 4000)})
	case "cl", "dn", "up":
		c.put(map[string]any{"t": m.T, "b": m.B})
	case "sc":
		c.put(map[string]any{"t": "sc", "x": m.X, "y": m.Y})
	case "tx":
		c.put(map[string]any{"t": "tx", "s": m.S})
	case "ky":
		c.put(map[string]any{"t": "ky", "k": m.K, "m": m.M})
	}
	return true
}

// hop takes the mouse to a PC that was chosen by name on the phone; an empty name brings it home.
func (c *crossing) hop(id string) error {
	if ses := c.away(); ses != nil {
		if ses.d.ID == id {
			return nil
		}
		c.back(ses, "", 0)
	}
	if id == "" {
		return nil
	}
	ses, err := c.s.pcSession(id)
	if err != nil {
		return err
	}
	c.s.mu.Lock()
	side, locked, old := ses.d.Link.Side, ses.locked, ses.old
	c.s.mu.Unlock()
	if locked {
		return errorf(ses.d.Name + " is locked. Unlock it first.")
	}
	if old {
		return errorf("Update Phone Remote on " + ses.d.Name + ".")
	}
	c.enter(ses, side, 32767, c.s.p.Cursor())
	return nil
}

type errorf string

func (e errorf) Error() string { return string(e) }

// deskList is what the phone shows for choosing a PC.
func (s *server) deskList() ([]map[string]any, string) {
	s.mu.Lock()
	out := []map[string]any{}
	for _, d := range s.cfg.Devices {
		if d.Link != nil {
			out = append(out, map[string]any{"id": d.ID, "n": d.Name, "on": d.session != nil && !d.session.locked && !d.session.old, "locked": d.session != nil && d.session.locked})
		}
	}
	s.mu.Unlock()
	at := ""
	if ses := s.cross.away(); ses != nil {
		at = ses.d.ID
	}
	return out, at
}

// ---- this PC as the one that is controlled; used only where messages are read ----

type guest struct {
	s       *server
	side    string
	in      bool
	at      image.Point
	last    time.Time
	keys    map[int][3]int
	buttons map[string]bool
}

func (g *guest) enter(side string, frac int) {
	g.leave()
	if g.s.p.Locked() == 1 {
		return
	}
	g.in, g.side = true, side
	g.s.cross.guest.Add(1)
	g.at, g.last = enterAt(g.s.p.Monitors(), side, frac), time.Now()
	g.s.p.Place(g.at.X, g.at.Y)
}

// move returns true when the pointer is pushed out where it came in.
func (g *guest) move(dx, dy int) (bool, int) {
	if !g.in {
		return false, 0
	}
	if time.Since(g.last) > 300*time.Millisecond { // somebody may have used this PC's own mouse
		g.at = g.s.p.Cursor()
	}
	g.last = time.Now()
	to, side, frac := step(g.s.p.Monitors(), g.at, dx, dy)
	if side != "" && side == g.side && len(g.buttons) == 0 {
		return true, frac
	}
	if to != g.at {
		g.at = to
		g.s.p.Place(to.X, to.Y)
	}
	return false, 0
}

func (g *guest) key(vk, scan int, ext, down bool) {
	if vk <= 0 || vk > 254 {
		return
	}
	e := 0
	if ext {
		e = 1
	}
	if down {
		g.keys[vk] = [3]int{vk, scan, e}
	} else {
		delete(g.keys, vk)
	}
	g.s.p.RawKey(vk, scan&0xFFFF, ext, down)
}

func (g *guest) hold(b string, down bool) {
	if down {
		g.buttons[b] = true
	} else {
		delete(g.buttons, b)
	}
}

// leave lets go of everything, so that no key stays down when the other PC disappears.
func (g *guest) leave() {
	for _, k := range g.keys {
		g.s.p.RawKey(k[0], k[1], k[2] == 1, false)
	}
	for b := range g.buttons {
		g.s.p.Button(b, false)
	}
	clear(g.keys)
	clear(g.buttons)
	if g.in {
		g.in = false
		g.s.cross.guest.Add(-1)
	}
}

// fromDesk handles what only a PC sends. True when it was one of those.
func (s *server) fromDesk(ses *session, m *msg) bool {
	g := ses.guest
	if g == nil {
		return false
	}
	switch m.T {
	case "in":
		g.enter(m.K, m.X)
	case "leave":
		g.leave()
	case "mv":
		if out, frac := g.move(clamp(m.X, 8000), clamp(m.Y, 8000)); out {
			g.leave()
			ses.c.send(map[string]any{"t": "out", "k": g.side, "x": frac})
		}
	case "kd":
		g.key(m.X, m.Y, m.B == "e", m.O)
	case "dn", "up":
		g.hold(m.B, m.T == "dn")
		return false
	case "at":
		if m.K == "down" || m.K == "up" {
			g.hold("l", m.K == "down")
		}
		return false
	case "clip", "clipget":
		if m.K != "desk" {
			return false
		}
		go func() {
			if s.p.Locked() == 1 {
				return
			}
			if m.T == "clip" {
				if err := s.p.ClipSet(m.S); err != nil {
					log.Println("clipboard:", err)
				}
			} else if t, err := s.p.ClipShare(); err == nil && t != "" {
				if b := clipMsg(t); len(b) <= clipMax {
					ses.c.sendRaw(b)
				}
			}
		}()
	case "unlock", "quick", "enrolled", "notes", "rest", "gp", "laser", "pow": // a phone's business
	default:
		return false
	}
	return true
}
