package main

// Signing in after a restart. Nobody is signed in then, so the PC program is not running.
// A small Windows service answers the phone until somebody is. Each user's PC program hands the
// service what it needs: the phones that may unlock, and the password sealed with a secret that
// only the phone holds. The service cannot open that password without the phone's fingerprint.

type signinDevice struct {
	ID, Name, User string
	Key, Sealed    []byte
}

type signinRecord struct {
	PCID    string
	Relay   *relayConfig
	Devices []signinDevice
}

type signinReply struct {
	Quick map[string][]byte // what a tap opens after a sign-in that the finger approved
}

// signinRecord lists all phones, so that one without unlock is told why instead of being turned away.
// With no unlock set up at all the list is empty, and the service has nothing to answer for.
func (s *server) signinRecord() signinRecord {
	s.mu.Lock()
	defer s.mu.Unlock()
	r := signinRecord{PCID: s.cfg.PCID, Relay: s.cfg.Relay}
	unlock := false
	for _, d := range s.cfg.Devices {
		if d.PC || d.Link != nil { // only phones sign in
			continue
		}
		unlock = unlock || len(d.Sealed) > 0
		k, err := s.p.Unprotect(d.Key)
		if err != nil {
			continue
		}
		r.Devices = append(r.Devices, signinDevice{d.ID, d.Name, d.User, k, d.Sealed})
	}
	if !unlock {
		r.Devices = nil
	}
	return r
}

func (s *server) takeQuick(r signinReply) {
	s.mu.Lock()
	defer s.mu.Unlock()
	for id, q := range r.Quick {
		if d := s.find(id); d != nil && len(d.Sealed) > 0 {
			d.quick = q
		}
	}
}

// newSignInServer answers phones of all users who set up unlock. It writes no config file.
func newSignInServer(p platform, port int, name string) *server {
	s := &server{p: p, port: port, name: name, handling: make(chan struct{}, 8), owners: map[string]signinRecord{}}
	s.cross.init(s)
	go s.watchLock()
	return s
}

// setOwner replaces what one Windows user registered, and returns the passes waiting for that user.
func (s *server) setOwner(sid string, r signinRecord) (signinReply, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	out := signinReply{Quick: map[string][]byte{}}
	old := map[string]*device{}
	keep := []*device{}
	for _, d := range s.cfg.Devices {
		if d.owner == sid {
			old[d.ID] = d
		} else {
			keep = append(keep, d)
		}
	}
	if len(r.Devices) > 32 {
		r.Devices = r.Devices[:32]
	}
	for _, x := range r.Devices {
		taken := false
		for _, d := range keep {
			taken = taken || d.ID == x.ID // another user's phone is never replaced
		}
		k, err := s.p.Protect(x.Key)
		if err != nil {
			return out, err
		}
		if taken || len(x.Key) != 32 {
			continue
		}
		d := old[x.ID]
		if d == nil {
			d = &device{ID: x.ID, owner: sid}
		}
		if d.quick != nil {
			out.Quick[d.ID] = d.quick
			d.quick = nil
		}
		delete(old, x.ID)
		d.Name, d.User, d.Key, d.Sealed = x.Name, x.User, k, x.Sealed
		keep = append(keep, d)
	}
	for _, d := range old {
		if d.session != nil {
			d.session.c.rw.Close()
		}
	}
	s.cfg.Devices = keep
	if len(r.Devices) == 0 {
		delete(s.owners, sid)
		return out, nil
	}
	if o, known := s.owners[sid]; known && o.Relay != nil && r.Relay != nil && *o.Relay == *r.Relay {
		r.Relay = o.Relay // the same link stays up
	}
	s.owners[sid] = r
	if !s.linked[sid] {
		if s.linked == nil {
			s.linked = map[string]bool{}
		}
		s.linked[sid] = true
		go s.relayLoop(func() *relayConfig {
			s.mu.Lock()
			defer s.mu.Unlock()
			return s.owners[sid].Relay
		})
	}
	return out, nil
}

// relayOf is what a phone is told about internet mode. Call with the lock held.
func (s *server) relayOf(d *device) *relayConfig {
	if s.owners != nil {
		return s.owners[d.owner].Relay
	}
	return s.cfg.Relay
}

// knowsPC tells whether a discovery question is meant for this PC.
func (s *server) knowsPC(id string) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	for _, o := range s.owners {
		if o.PCID == id {
			return true
		}
	}
	return s.owners == nil && s.cfg.PCID == id
}
