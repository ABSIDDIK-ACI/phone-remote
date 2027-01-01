package main

// Copying files between phone and PC over the encrypted link. Both sides can list folders of the
// other and copy files from them. There is no message for deleting, moving, renaming or replacing:
// a copy always gets a name that is not in use yet.
//
// Either side starts an operation with its own number (phone odd, PC even):
//   ls  p,n        -> ls  p,up,e[],more
//   get p,n        -> meta n,s   then data, end   <- ack, ok
//   put n,s        -> go         then data, end   <- ack, ok (p is a synced folder, n a path in it)
//   tree p         -> ls         all files in a synced folder, names are paths in it
//   pair, unpair p -> ok         allows a folder for sync, also while the PC is locked
//   again k      -> ok         the side that started file k is asked to start it once more
//   read p,n,o,c -> part s,m  then at most c bytes from o on as data, end   (only looked at, not kept)
// Every file has a key k that stays the same when it is tried again.
// stop ends an operation, err explains why one failed. Data frames are 1, number, bytes.
import (
	"encoding/binary"
	"encoding/hex"
	"errors"
	"io"
	"io/fs"
	"log"
	"os"
	"path/filepath"
	"runtime"
	"sort"
	"strings"
	"sync"
	"time"
	"unicode"
	"unicode/utf8"
)

type fentry struct {
	Name string `json:"n"`
	Dir  bool   `json:"d,omitempty"`
	Size int64  `json:"s"`
	Time int64  `json:"m,omitempty"` // seconds
	Path string `json:"p,omitempty"` // only for the starting places
}

type fmsg struct {
	T    string   `json:"t"`
	I    uint32   `json:"i"`
	Op   string   `json:"op"`
	Path string   `json:"p,omitempty"`
	Name string   `json:"n,omitempty"`
	Size int64    `json:"s"`
	List []fentry `json:"e,omitempty"`
	Up   string   `json:"up,omitempty"`
	More bool     `json:"more,omitempty"`
	Err  string   `json:"x,omitempty"`
	Time int64    `json:"m,omitempty"`
	Key  string   `json:"k,omitempty"`
	At   int64    `json:"o,omitempty"`
	Len  int64    `json:"c,omitempty"`
	Rel  bool     `json:"r,omitempty"` // the name is a path inside a synced folder
}

// move is one file on its way.
type move struct {
	num      uint32
	uid      int
	dev      string
	devName  string
	name     string
	path     string // where it was saved on this PC
	in       bool
	size     int64 // -1 when unknown
	done     int64
	acked    int64
	unacked  int64
	state    string // wait, run, done, fail, stop
	err      string
	to       string // folder it goes to
	time     int64
	f        *os.File
	src      io.Reader
	finished chan struct{}

	key       string
	own       bool   // started on this PC
	from      string // own file to send; empty when it came through the settings page
	dir, file string // own copy from the phone: where it is there
}

type fileSide struct {
	s     *server
	ses   *session
	mu    *sync.Mutex // shared by all phones, guards every move
	cond  *sync.Cond
	pull  sync.Mutex // one copy from the phone at a time
	next  uint32
	moves map[uint32]*move
	calls map[uint32]chan fmsg
	over  bool
	looks chan struct{} // how many pieces are read at once
}

func newFileSide(s *server, ses *session) *fileSide {
	f := &fileSide{s: s, ses: ses, mu: &s.fmu, moves: map[uint32]*move{}, calls: map[uint32]chan fmsg{}, looks: make(chan struct{}, 4)}
	f.cond = sync.NewCond(f.mu)
	return f
}

// flow is how much is sent at once and how much may be on the way. Small steps keep the mouse
// quick over Bluetooth while a file is being copied.
func flow(via string) (chunk int, window int64) {
	if via == "Bluetooth" {
		return 8 << 10, 64 << 10
	}
	return 48 << 10, 2 << 20
}

func (f *fileSide) send(m fmsg) error { m.T = "f"; return f.ses.c.send(m) }

func (s *server) filesAllowed() error {
	if s.owners != nil || s.p.Locked() == 1 {
		return errors.New("Unlock the PC first.")
	}
	return nil
}

var errFar = errors.New("Files are copied only when the phone is near the PC, over Wi-Fi, a hotspot or Bluetooth.")

// handle runs on the reading side of the link, in the order the phone sent things.
func (f *fileSide) handle(m fmsg) {
	if f.ses.via == viaInternet {
		if m.Op != "err" && m.Op != "stop" {
			f.send(fmsg{I: m.I, Op: "err", Err: errFar.Error()})
		}
		return
	}
	f.mu.Lock()
	x, call := f.moves[m.I], f.calls[m.I]
	f.mu.Unlock()
	if isPC(f.ses.d) && (m.Op == "pair" || m.Op == "unpair" || m.Op == "tree" || m.Rel) {
		f.send(fmsg{I: m.I, Op: "err", Err: "Folders are synced only with phones."})
		return
	}
	switch m.Op {
	case "ls":
		if call != nil {
			select {
			case call <- m:
			default:
			}
			return
		}
		go f.list(m)
	case "get":
		go f.serveGet(m)
	case "read":
		go f.look(m)
	case "tree":
		go f.tree(m)
	case "pair", "unpair":
		go f.pair(m)
	case "put":
		f.servePut(m)
	case "meta":
		if x != nil && x.in && x.f == nil {
			f.mu.Lock()
			x.size, x.time = m.Size, m.Time
			f.mu.Unlock()
			if err := f.begin(x, m.Name); err != nil {
				f.fail(x, err.Error(), true)
			}
		}
	case "go":
		if x != nil && !x.in {
			go f.body(x)
		}
	case "ack":
		if x != nil {
			f.mu.Lock()
			x.acked = max(x.acked, min(m.Size, x.done))
			f.cond.Broadcast()
			f.mu.Unlock()
		}
	case "end":
		if x != nil && x.in {
			f.saved(x)
		}
	case "again":
		go func() {
			if err := f.s.retryKey(f.ses.d.ID, m.Key); err != nil {
				f.send(fmsg{I: m.I, Op: "err", Err: err.Error()})
				return
			}
			f.send(fmsg{I: m.I, Op: "ok"})
		}()
	case "ok":
		if call != nil {
			select {
			case call <- m:
			default:
			}
		}
		if x != nil && !x.in {
			f.finish(x, "done", "")
		}
	case "stop":
		if x != nil {
			f.finish(x, "stop", "")
		}
	case "err":
		if call != nil {
			select {
			case call <- m:
			default:
			}
		}
		if x != nil {
			f.finish(x, "fail", m.Err)
		}
	}
}

func isPC(d *device) bool { return d.PC || d.Link != nil }

func (f *fileSide) data(b []byte) {
	if len(b) < 5 {
		return
	}
	n := binary.BigEndian.Uint32(b[1:])
	b = b[5:]
	f.mu.Lock()
	x := f.moves[n]
	f.mu.Unlock()
	if x == nil || !x.in || x.f == nil {
		return // stopped a moment ago
	}
	if _, err := x.f.Write(b); err != nil {
		log.Println("write:", err)
		f.fail(x, "The file could not be saved. The disk may be full.", true)
		return
	}
	_, window := flow(f.ses.via)
	f.mu.Lock()
	x.done += int64(len(b))
	x.unacked += int64(len(b))
	ack := x.unacked >= window/4
	if ack {
		x.unacked = 0
	}
	at := x.done
	f.mu.Unlock()
	if ack {
		f.send(fmsg{I: n, Op: "ack", Size: at})
	}
}

// ---- the PC's folders ----

func (f *fileSide) list(m fmsg) {
	p := m.Path
	if m.Name != "" {
		p = filepath.Join(p, m.Name)
	}
	err := f.allowed(p)
	var out fmsg
	if err == nil {
		out, err = f.s.listFolder(m.Path, m.Name)
	}
	f.sendList(m.I, out, err)
}

// allowed: the PC is unlocked, or the folder was chosen for sync while it was.
func (f *fileSide) allowed(p string) error {
	err := f.s.filesAllowed()
	if err != nil && f.s.owners == nil && p != "" {
		f.s.mu.Lock()
		defer f.s.mu.Unlock()
		p = filepath.Clean(p)
		for _, r := range f.ses.d.Sync {
			if leadsInto(r, p) {
				return nil
			}
		}
	}
	return err
}

// syncRoot checks that a folder was chosen for sync and not switched off on the PC since.
func (f *fileSide) syncRoot(p string) (string, error) {
	f.s.mu.Lock()
	defer f.s.mu.Unlock()
	if f.s.owners == nil {
		for _, r := range f.ses.d.Sync {
			if filepath.Clean(p) == r {
				return r, nil
			}
		}
	}
	return "", errors.New("This folder is not set up for sync on the PC. Remove it here and add it again.")
}

func (f *fileSide) pair(m fmsg) {
	err := func() error {
		if m.Op == "unpair" {
			return f.s.syncOff(f.ses.d.ID, filepath.Clean(m.Path))
		}
		if err := f.s.filesAllowed(); err != nil {
			return err
		}
		p, err := inside(m.Path, "")
		if err != nil {
			return err
		}
		if i, err := os.Stat(p); err != nil || !i.IsDir() {
			return errNoFolder
		}
		if filepath.Dir(p) == p || strings.EqualFold(p, os.Getenv("SystemRoot")) || strings.EqualFold(p, os.Getenv("ProgramFiles")) {
			return errors.New("Choose a folder, not a whole drive or a Windows folder.")
		}
		f.s.mu.Lock()
		defer f.s.mu.Unlock()
		for _, r := range f.ses.d.Sync {
			if r == p {
				return nil
			}
		}
		f.ses.d.Sync = append(f.ses.d.Sync, p)
		return f.s.save()
	}()
	if err != nil {
		f.send(fmsg{I: m.I, Op: "err", Err: err.Error()})
		return
	}
	f.send(fmsg{I: m.I, Op: "ok"})
}

func (s *server) syncOff(id, p string) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	d := s.find(id)
	if d == nil {
		return errors.New("Phone not found.")
	}
	keep := []string{}
	for _, r := range d.Sync {
		if r != p {
			keep = append(keep, r)
		}
	}
	d.Sync = keep
	return s.save()
}

const maxTree = 20000

func (f *fileSide) tree(m fmsg) {
	root, err := f.syncRoot(m.Path)
	out := fmsg{Path: root, List: []fentry{}}
	if err == nil {
		if _, e := os.ReadDir(root); e != nil {
			err = errNoFolder // a missing folder must not look like an empty one
		}
	}
	if err == nil {
		err = filepath.WalkDir(root, func(p string, e fs.DirEntry, err error) error {
			if err != nil || p == root {
				return nil
			}
			i, err := e.Info()
			if err != nil || hiddenFile(e.Name(), i) || strings.HasPrefix(e.Name(), partName) {
				if e.IsDir() {
					return fs.SkipDir
				}
				return nil
			}
			if i.Mode().IsRegular() && time.Since(i.ModTime()) > 5*time.Second { // still being written: next time
				r, _ := filepath.Rel(root, p)
				out.List = append(out.List, fentry{Name: filepath.ToSlash(r), Size: i.Size(), Time: i.ModTime().Unix()})
				if len(out.List) > maxTree {
					return errors.New("This folder has more than 20,000 files. Choose a smaller one.")
				}
			}
			return nil
		})
	}
	f.sendList(m.I, out, err)
}

// inFolder turns a path inside a synced folder into a path on this PC. clean makes new names safe.
func inFolder(root, rel string, clean bool) (string, error) {
	p := root
	parts := strings.Split(rel, "/")
	if rel == "" || len(parts) > 40 {
		return "", errNoFolder
	}
	for _, n := range parts {
		if clean && n != "." && n != ".." && n != "" {
			n = cleanName(n)
		}
		if n == "" {
			return "", errNoFolder
		}
		var err error
		if p, err = inside(p, n); err != nil {
			return "", err
		}
	}
	if !clean && !leadsInto(root, p) {
		return "", errNoFolder
	}
	return p, nil
}

// leadsInto is true when p is root or in it, also after following links.
func leadsInto(root, p string) bool {
	a, err := filepath.EvalSymlinks(root)
	b, err2 := filepath.EvalSymlinks(p)
	return err == nil && err2 == nil && (a == b || strings.HasPrefix(b, strings.TrimRight(a, string(filepath.Separator))+string(filepath.Separator)))
}

func (f *fileSide) sendList(num uint32, out fmsg, err error) {
	if err != nil {
		f.send(fmsg{I: num, Op: "err", Err: err.Error()})
		return
	}
	all := out.List
	for {
		n, size := 0, 0
		for n < len(all) && size < 40<<10 {
			size += 2*len(all[n].Name) + len(all[n].Path) + 60
			n++
		}
		part := fmsg{I: num, Op: "ls", Path: out.Path, Up: out.Up, List: all[:n], More: n < len(all)}
		all = all[n:]
		if f.send(part) != nil || !part.More {
			return
		}
	}
}

var errUnreadable = errors.New("This file cannot be read.")
var errNoFolder = errors.New("This folder cannot be opened.")

// inside joins a folder and a name from the other side, and refuses anything that is not a plain local path.
func inside(dir, name string) (string, error) {
	if !filepath.IsAbs(dir) || strings.ContainsRune(dir, 0) || strings.HasPrefix(dir, `\\`) || strings.HasPrefix(dir, "//") {
		return "", errNoFolder
	}
	if name != "" && (name == "." || name == ".." || strings.ContainsAny(name, "/\x00") || runtime.GOOS == "windows" && strings.ContainsAny(name, `\:`)) {
		return "", errNoFolder
	}
	return filepath.Join(dir, name), nil
}

func (s *server) listFolder(dir, name string) (fmsg, error) {
	if dir == "" {
		return fmsg{List: s.p.Places()}, nil
	}
	p, err := inside(dir, name)
	if err != nil {
		return fmsg{}, err
	}
	es, err := os.ReadDir(p)
	if err != nil {
		return fmsg{}, errNoFolder
	}
	out := fmsg{Path: p, List: []fentry{}}
	if up := filepath.Dir(p); up != p {
		out.Up = up
	}
	for _, e := range es {
		full := filepath.Join(p, e.Name())
		i, err := e.Info()
		if err != nil || hiddenFile(e.Name(), i) || strings.HasPrefix(e.Name(), partName) {
			continue
		}
		if i.Mode()&fs.ModeSymlink != 0 {
			if i, err = os.Stat(full); err != nil {
				continue
			}
		}
		if i.IsDir() {
			out.List = append(out.List, fentry{Name: e.Name(), Dir: true, Time: i.ModTime().Unix()})
		} else if i.Mode().IsRegular() {
			out.List = append(out.List, fentry{Name: e.Name(), Size: i.Size(), Time: i.ModTime().Unix()})
		}
	}
	sort.SliceStable(out.List, func(a, b int) bool {
		x, y := out.List[a], out.List[b]
		if x.Dir != y.Dir {
			return x.Dir
		}
		return strings.ToLower(x.Name) < strings.ToLower(y.Name)
	})
	if len(out.List) > 5000 {
		out.List = out.List[:5000]
	}
	return out, nil
}

// ---- moves ----

func (f *fileSide) add(x *move) *move {
	x.dev, x.devName, x.finished = f.ses.d.ID, f.ses.d.Name, make(chan struct{})
	if x.state == "" {
		x.state = "run"
	}
	f.mu.Lock()
	if x.num == 0 {
		f.next += 2
		x.num, x.own = f.next, true
		if x.key == "" {
			x.key = hex.EncodeToString(randBytes(8))
		}
	}
	if f.over || f.moves[x.num] != nil {
		x.state, x.err = "fail", "The connection dropped."
		close(x.finished)
	} else {
		f.moves[x.num] = x
	}
	defer f.mu.Unlock()
	for i, o := range f.s.moves { // another try takes the place of the one that failed
		if o.key != "" && o.key == x.key && o.dev == x.dev && o.failed() {
			x.uid = o.uid
			f.s.moves[i] = x
			return x
		}
	}
	f.s.moveID++
	x.uid = f.s.moveID
	f.s.moves = append(f.s.moves, x)
	for i := 0; len(f.s.moves) > 60 && i < len(f.s.moves); { // forget old ones; failed ones stay much longer, to be tried again
		if o := f.s.moves[i]; o.state == "done" || o.failed() && len(f.s.moves) > 2000 {
			f.s.moves = append(f.s.moves[:i], f.s.moves[i+1:]...)
		} else {
			i++
		}
	}
	return x
}

func (f *fileSide) serveGet(m fmsg) {
	bad := func(e string) { f.send(fmsg{I: m.I, Op: "err", Err: e}) }
	var p string
	var err error
	if m.Rel {
		if p, err = f.syncRoot(m.Path); err == nil {
			p, err = inFolder(p, m.Name, false)
		}
	} else if p, err = inside(m.Path, m.Name); err == nil {
		if err := f.allowed(p); err != nil {
			bad(err.Error())
			return
		}
	}
	if err != nil || m.Name == "" {
		bad("This file cannot be read.")
		return
	}
	i, err := os.Stat(p)
	if err != nil || !i.Mode().IsRegular() {
		bad("This file cannot be read.")
		return
	}
	h, err := os.Open(p)
	if err != nil {
		bad("This file cannot be read. Another program may be using it.")
		return
	}
	x := f.add(&move{num: m.I, key: m.Key, name: filepath.Base(p), size: i.Size(), f: h, src: h})
	f.mu.Lock()
	refused := x.state != "run"
	f.mu.Unlock()
	if refused {
		h.Close()
		return
	}
	if f.send(fmsg{I: m.I, Op: "meta", Name: x.name, Size: x.size, Time: i.ModTime().Unix()}) == nil {
		f.body(x)
	}
}

const maxLook = 1 << 20

// look sends a piece of a file, for showing it on the phone without copying it there.
func (f *fileSide) look(m fmsg) {
	f.looks <- struct{}{}
	defer func() { <-f.looks }()
	err := func() error {
		p, err := inside(m.Path, m.Name)
		if err != nil || m.Name == "" || m.At < 0 || m.Len <= 0 {
			return errUnreadable
		}
		if err := f.allowed(p); err != nil {
			return err
		}
		i, err := os.Stat(p)
		if err != nil || !i.Mode().IsRegular() {
			return errUnreadable
		}
		h, err := os.Open(p)
		if err != nil {
			return errors.New("This file cannot be read. Another program may be using it.")
		}
		defer h.Close()
		chunk, _ := flow(f.ses.via)
		left := min(m.Len, maxLook, max(0, i.Size()-m.At))
		if err := f.send(fmsg{I: m.I, Op: "part", Size: i.Size(), Time: i.ModTime().Unix()}); err != nil {
			return nil
		}
		buf := make([]byte, 5+chunk)
		buf[0] = 1
		binary.BigEndian.PutUint32(buf[1:], m.I)
		for at := m.At; left > 0; {
			n := int(min(left, int64(chunk)))
			if _, err := h.ReadAt(buf[5:5+n], at); err != nil && err != io.EOF {
				return errUnreadable
			}
			if f.ses.c.sendRaw(buf[:5+n]) != nil {
				return nil
			}
			at, left = at+int64(n), left-int64(n)
		}
		f.send(fmsg{I: m.I, Op: "end"})
		return nil
	}()
	if err != nil {
		f.send(fmsg{I: m.I, Op: "err", Err: err.Error()})
	}
}

func (f *fileSide) servePut(m fmsg) {
	name, to := m.Name, f.s.p.SaveDir()
	var err error
	if f.s.owners != nil {
		err = f.s.filesAllowed()
	} else if m.Rel {
		if to, err = f.syncRoot(m.Path); err == nil {
			if to, err = inFolder(to, m.Name, true); err == nil {
				to, name = filepath.Dir(to), filepath.Base(to)
			}
		}
	}
	if err != nil {
		f.send(fmsg{I: m.I, Op: "err", Err: err.Error()})
		return
	}
	x := f.add(&move{num: m.I, key: m.Key, name: name, to: to, size: m.Size, time: m.Time, in: true})
	if err := f.begin(x, name); err != nil {
		f.fail(x, err.Error(), true)
		return
	}
	f.send(fmsg{I: m.I, Op: "go"})
}

// body sends the file, never having more than the window on the way.
func (f *fileSide) body(x *move) {
	chunk, window := flow(f.ses.via)
	buf := make([]byte, 5+chunk)
	buf[0] = 1
	binary.BigEndian.PutUint32(buf[1:], x.num)
	for {
		n, err := io.ReadFull(x.src, buf[5:])
		if n > 0 {
			f.mu.Lock()
			for x.state == "run" && x.done-x.acked+int64(n) > window {
				f.cond.Wait()
			}
			live := x.state == "run"
			x.done += int64(n)
			f.mu.Unlock()
			if !live {
				return
			}
			if f.ses.c.sendRaw(buf[:5+n]) != nil {
				return // the end of the link ends the move
			}
		}
		if err == io.EOF || err == io.ErrUnexpectedEOF {
			break
		}
		if err != nil {
			f.fail(x, "The file could not be read.", true)
			return
		}
	}
	f.mu.Lock()
	short := x.size >= 0 && x.done != x.size
	f.mu.Unlock()
	if short {
		f.fail(x, "The file changed while it was being copied.", true)
		return
	}
	f.send(fmsg{I: x.num, Op: "end"})
}

var badNames = map[string]bool{"con": true, "prn": true, "aux": true, "nul": true}

func init() {
	for _, c := range "123456789" {
		badNames["com"+string(c)], badNames["lpt"+string(c)] = true, true
	}
}

// cleanName makes a name from the other side safe to use as a file name here.
func cleanName(n string) string {
	n = strings.Map(func(r rune) rune {
		if unicode.IsControl(r) || r == utf8.RuneError || strings.ContainsRune(`<>:"/\|?*`, r) || r >= 0x202A && r <= 0x202E || r >= 0x2066 && r <= 0x2069 {
			return '_'
		}
		return r
	}, n)
	n = strings.TrimRight(strings.TrimLeft(n, " "), ". ")
	ext := filepath.Ext(n)
	base := []rune(strings.TrimSuffix(n, ext))
	if len([]rune(ext)) > 20 {
		base, ext = []rune(n), ""
	}
	if len(base) > 120 {
		base = base[:120]
	}
	first, _, _ := strings.Cut(string(base), ".")
	if len(base) == 0 || badNames[strings.ToLower(strings.TrimSpace(first))] {
		base = append([]rune("file "), base...)
	}
	return string(base) + ext
}

// createNew never replaces a file: it adds a number until the name is free.
func createNew(dir, name string) (*os.File, error) {
	ext := filepath.Ext(name)
	base := strings.TrimSuffix(name, ext)
	for i := 1; i < 10000; i++ {
		n := name
		if i > 1 {
			n = base + " (" + itoa(i) + ")" + ext
		}
		h, err := os.OpenFile(filepath.Join(dir, n), os.O_CREATE|os.O_EXCL|os.O_WRONLY, 0600)
		if !errors.Is(err, fs.ErrExist) {
			return h, err
		}
	}
	return nil, fs.ErrExist
}

// partName starts the name of a copy that is not complete yet.
const partName = ".phoneremote-part-"

func (f *fileSide) begin(x *move, name string) error {
	dir := x.to
	if err := os.MkdirAll(dir, 0700); err != nil {
		return errors.New("The folder for received files could not be made.")
	}
	h, err := createNew(dir, partName+hex.EncodeToString(randBytes(6)))
	if err != nil {
		return errors.New("The file could not be saved.")
	}
	f.mu.Lock()
	live := x.state == "run"
	if live {
		x.f, x.path, x.name = h, h.Name(), cleanName(name)
	}
	f.mu.Unlock()
	if !live {
		h.Close()
		os.Remove(h.Name())
	}
	return nil
}

func (f *fileSide) saved(x *move) {
	f.mu.Lock()
	ok := x.f != nil && (x.size < 0 || x.done == x.size)
	f.mu.Unlock()
	if !ok {
		f.fail(x, "The file did not arrive complete.", true)
		return
	}
	if err := x.f.Close(); err != nil {
		f.fail(x, "The file could not be saved. The disk may be full.", true)
		return
	}
	if x.time > 0 {
		os.Chtimes(x.path, time.Time{}, time.Unix(x.time, 0))
	}
	// Take a free name first, then put the finished file in its place. Nothing of the user's is replaced.
	h, err := createNew(x.to, x.name)
	if err == nil {
		h.Close()
		if err = os.Rename(x.path, h.Name()); err != nil {
			os.Remove(h.Name())
		}
	}
	if err != nil {
		f.fail(x, "The file could not be saved.", true)
		return
	}
	at := x.time
	if i, err := os.Stat(h.Name()); err == nil {
		at = i.ModTime().Unix()
	}
	f.mu.Lock()
	x.name = filepath.Base(h.Name())
	f.mu.Unlock()
	f.finish(x, "done", "")
	f.send(fmsg{I: x.num, Op: "ok", Name: x.name, Time: at})
}

func (f *fileSide) fail(x *move, why string, tell bool) {
	f.finish(x, "fail", why)
	if tell {
		f.send(fmsg{I: x.num, Op: "err", Err: why})
	}
}

// finish ends a move once. An incomplete copy that this program just made is taken away again.
func (f *fileSide) finish(x *move, state, why string) {
	f.mu.Lock()
	if x.state != "run" && x.state != "wait" {
		f.mu.Unlock()
		return
	}
	x.state, x.err = state, why
	delete(f.moves, x.num)
	h := x.f
	f.cond.Broadcast()
	f.mu.Unlock()
	if h != nil {
		h.Close()
		if x.in && state != "done" {
			os.Remove(x.path)
		}
	}
	close(x.finished)
}

func (f *fileSide) stop(x *move) {
	f.finish(x, "stop", "")
	f.send(fmsg{I: x.num, Op: "stop"})
}

func (f *fileSide) close() {
	f.mu.Lock()
	f.over = true
	var all []*move
	for _, x := range f.moves {
		all = append(all, x)
	}
	for i, c := range f.calls {
		close(c)
		delete(f.calls, i)
	}
	f.mu.Unlock()
	for _, x := range all {
		f.finish(x, "fail", "The connection dropped.")
	}
}

// ---- what the settings page can ask for ----

func (s *server) side(id string) (*fileSide, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	d := s.find(id)
	if d != nil && d.session == nil && isPC(d) {
		return nil, errors.New(d.Name + " is not connected. Open Phone Remote there.")
	}
	if d == nil || d.session == nil {
		return nil, errors.New("Open the app on the phone and wait until it shows Connected.")
	}
	if d.session.via == viaInternet {
		return nil, errFar
	}
	if !d.session.canFiles {
		return nil, errors.New("Update Phone Remote on " + d.Name + " to copy files.")
	}
	return d.session.files, nil
}

func (s *server) phoneFolder(id, path, name string) (any, error) {
	f, err := s.side(id)
	if err != nil {
		return nil, err
	}
	c := make(chan fmsg, 64)
	f.mu.Lock()
	if f.over {
		f.mu.Unlock()
		return nil, errors.New("The connection dropped.")
	}
	f.next += 2
	n := f.next
	f.calls[n] = c
	f.mu.Unlock()
	defer func() {
		f.mu.Lock()
		delete(f.calls, n)
		f.mu.Unlock()
	}()
	f.send(fmsg{I: n, Op: "ls", Path: path, Name: name})
	all := []fentry{}
	for {
		select {
		case m, ok := <-c:
			if !ok {
				return nil, errors.New("The connection dropped.")
			}
			if m.Op == "err" {
				return nil, errors.New(m.Err)
			}
			all = append(all, m.List...)
			if !m.More {
				return map[string]any{"path": m.Path, "up": m.Up, "list": all}, nil
			}
		case <-time.After(20 * time.Second):
			return nil, errors.New(f.ses.d.Name + " did not answer.")
		}
	}
}

// copyFromPhone copies one file after the other.
func (s *server) copyFromPhone(id, path string, names []string) error {
	f, err := s.side(id)
	if err != nil {
		return err
	}
	if len(names) > 500 {
		return errors.New("Choose at most 500 files at a time.")
	}
	xs := []*move{}
	for _, n := range names {
		xs = append(xs, f.add(&move{name: n, dir: path, file: n, to: s.p.SaveDir(), size: -1, in: true, state: "wait"}))
	}
	go f.inTurn(xs)
	return nil
}

// inTurn starts waiting files one after the other: copies from the phone, and files to send again.
func (f *fileSide) inTurn(xs []*move) {
	f.pull.Lock()
	defer f.pull.Unlock()
	for _, x := range xs {
		ask := fmsg{I: x.num, Key: x.key, Op: "get", Path: x.dir, Name: x.file}
		var h *os.File
		if !x.in {
			var i os.FileInfo
			var err error
			if h, err = os.Open(x.from); err == nil {
				i, err = h.Stat()
			}
			if err != nil || !i.Mode().IsRegular() {
				if h != nil {
					h.Close()
				}
				f.finish(x, "fail", errUnreadable.Error())
				continue
			}
			ask = fmsg{I: x.num, Key: x.key, Op: "put", Name: x.name, Size: i.Size(), Time: i.ModTime().Unix()}
			f.mu.Lock()
			x.size = i.Size()
			f.mu.Unlock()
		}
		f.mu.Lock()
		live := x.state == "wait"
		if live {
			x.state = "run"
			if h != nil {
				x.f, x.src = h, h
			}
		}
		f.mu.Unlock()
		if live {
			f.send(ask)
		} else if h != nil {
			h.Close()
		}
		<-x.finished
	}
}

// sendToPhone copies r to the phone and returns when the phone has saved it. from is the file's path, if known.
func (s *server) sendToPhone(id, name string, size, time int64, r io.Reader, from, key string) error {
	f, err := s.side(id)
	if err != nil {
		return err
	}
	x := f.add(&move{name: name, size: size, src: r, from: from, key: key})
	f.send(fmsg{I: x.num, Key: x.key, Op: "put", Name: name, Size: size, Time: time})
	<-x.finished
	if x.state == "stop" {
		return errors.New("Stopped.")
	}
	if x.state != "done" {
		return errors.New(x.err)
	}
	return nil
}

// ---- trying again ----

func (x *move) failed() bool { return x.state == "fail" || x.state == "stop" }

// retry starts a failed file once more. A file that the phone started is asked for there.
func (s *server) retry(uid int) error {
	s.fmu.Lock()
	var x *move
	for _, m := range s.moves {
		if m.uid == uid {
			x = m
		}
	}
	if x == nil || !x.failed() {
		s.fmu.Unlock()
		return nil // on its way again already
	}
	old := *x
	s.fmu.Unlock()
	f, err := s.side(old.dev)
	if err != nil {
		return err
	}
	switch {
	case old.key == "":
		return errors.New("Send this file again from the phone.")
	case !old.own:
		if err := f.again(old.key); err != nil {
			return err
		}
		s.fmu.Lock()
		defer s.fmu.Unlock()
		for i, m := range s.moves {
			if m == x { // the phone's new try makes its own line
				s.moves = append(s.moves[:i], s.moves[i+1:]...)
				break
			}
		}
		return nil
	case old.in:
		go f.inTurn([]*move{f.add(&move{key: old.key, name: old.file, dir: old.dir, file: old.file, to: s.p.SaveDir(), size: -1, in: true, state: "wait"})})
	case old.from != "":
		go f.inTurn([]*move{f.add(&move{key: old.key, name: filepath.Base(old.from), from: old.from, size: old.size, state: "wait"})})
	default: // only the page has it
		s.fmu.Lock()
		defer s.fmu.Unlock()
		if time.Since(s.pageSeen) > 4*time.Second || !s.pageHas[old.key] {
			return errors.New("Choose this file again in Phone Remote on the PC.")
		}
		s.pageAgain[old.key] = true
	}
	return nil
}

// retryKey is retry for the phone, which knows only the key.
func (s *server) retryKey(dev, key string) error {
	uid, state := 0, ""
	s.fmu.Lock()
	for _, m := range s.moves {
		if key != "" && m.key == key && m.dev == dev && m.own {
			uid, state = m.uid, m.state
		}
	}
	s.fmu.Unlock()
	if uid == 0 {
		return errors.New("The PC no longer knows this file. Choose it again.")
	}
	if state == "done" {
		return errors.New("This file has already arrived.")
	}
	return s.retry(uid)
}

// pageHolds notes which files the open settings page can send again, and returns the ones it should.
func (s *server) pageHolds(keys string) []string {
	s.fmu.Lock()
	defer s.fmu.Unlock()
	s.pageSeen, s.pageHas = time.Now(), map[string]bool{}
	for _, k := range strings.Split(keys, ",") {
		s.pageHas[k] = true
	}
	out := []string{}
	for k := range s.pageAgain {
		out = append(out, k)
	}
	s.pageAgain = map[string]bool{}
	return out
}

func (f *fileSide) again(key string) error {
	c := make(chan fmsg, 1)
	f.mu.Lock()
	if f.over {
		f.mu.Unlock()
		return errors.New("The connection dropped.")
	}
	f.next += 2
	n := f.next
	f.calls[n] = c
	f.mu.Unlock()
	defer func() {
		f.mu.Lock()
		delete(f.calls, n)
		f.mu.Unlock()
	}()
	f.send(fmsg{I: n, Op: "again", Key: key})
	select {
	case m, ok := <-c:
		if !ok {
			return errors.New("The connection dropped.")
		}
		if m.Op == "err" {
			return errors.New(m.Err)
		}
		return nil
	case <-time.After(20 * time.Second):
		return errors.New(f.ses.d.Name + " did not answer.")
	}
}

func (s *server) stopMove(uid int) {
	s.fmu.Lock()
	var x *move
	for _, m := range s.moves {
		if m.uid == uid {
			x = m
		}
	}
	s.fmu.Unlock()
	s.mu.Lock()
	var f *fileSide
	if x != nil {
		if d := s.find(x.dev); d != nil && d.session != nil {
			f = d.session.files
		}
	}
	s.mu.Unlock()
	if f == nil {
		return
	}
	f.mu.Lock()
	mine := f.moves[x.num] == x
	f.mu.Unlock()
	if mine {
		f.stop(x)
	}
}

func (s *server) moveList() []map[string]any {
	s.fmu.Lock()
	defer s.fmu.Unlock()
	out := []map[string]any{}
	for i := len(s.moves) - 1; i >= 0; i-- {
		x := s.moves[i]
		out = append(out, map[string]any{"id": x.uid, "phone": x.devName, "name": x.name, "in": x.in, "size": x.size, "done": x.done, "state": x.state, "err": x.err, "key": x.key, "again": x.failed() && x.key != "", "page": x.own && !x.in && x.from == ""})
	}
	return out
}
