package main

import (
	"log"
	"os"
	"path/filepath"
	"time"
)

// "Send to phone" in the Windows right-click menu starts this program once for every chosen file.
// Each start hands its file to the running copy, which collects them here.

const offerWait = 10 * time.Minute

type offer struct {
	paths []string
	at    time.Time
	told  bool
	timer *time.Timer
}

func (s *server) offerFiles(paths []string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if time.Since(s.offer.at) > offerWait {
		s.offer.paths = nil
	}
	for _, p := range paths {
		if filepath.IsAbs(p) {
			s.offer.paths = append(s.offer.paths, p)
		}
	}
	s.offer.at, s.offer.told = time.Now(), false
	if s.offer.timer != nil {
		s.offer.timer.Stop()
	}
	s.offer.timer = time.AfterFunc(700*time.Millisecond, s.settleOffer)
}

func (d *device) takesFiles() bool {
	return d.session != nil && d.session.canFiles && d.session.via != viaInternet
}

// settleOffer sends the files when it is clear where to. Otherwise they wait for a phone, or for a choice on the page.
func (s *server) settleOffer() {
	s.mu.Lock()
	if n := len(s.offer.paths); n == 0 || time.Since(s.offer.at) > offerWait {
		s.offer.paths = nil
		s.mu.Unlock()
		return
	}
	to, any := []string{}, false
	for _, d := range s.cfg.Devices {
		any = any || d.takesFiles()
		if d.takesFiles() && d.Link == nil && !d.PC { // the menu says phone, so a PC has to be chosen
			to = append(to, d.ID)
		}
	}
	what, told, known := count(len(s.offer.paths)), s.offer.told, len(s.cfg.Devices)
	s.offer.told = true
	log.Println("send to phone:", what, "for", len(to), "phones")
	s.mu.Unlock()
	switch {
	case len(to) == 1:
		s.sendOffer(to[0])
	case told:
	case any:
		s.p.OpenPage()
	case known == 0:
		s.dropOffer()
		s.p.Notify("Add your phone first. Open Phone Remote and choose Show code.")
	default:
		s.p.Notify("Open Phone Remote on your phone, near this PC. Then " + what + " will be sent.")
	}
}

func count(n int) string {
	if n == 1 {
		return "1 file"
	}
	return itoa(n) + " files"
}

func (s *server) dropOffer() {
	s.mu.Lock()
	s.offer.paths = nil
	s.mu.Unlock()
}

func (s *server) sendOffer(id string) {
	s.mu.Lock()
	paths := s.offer.paths
	s.offer.paths = nil
	d := s.find(id)
	name := ""
	if d != nil {
		name = d.Name
	}
	s.mu.Unlock()
	if len(paths) == 0 || d == nil {
		return
	}
	go func() {
		s.offerMu.Lock() // one group after the other
		defer s.offerMu.Unlock()
		sent, why := 0, ""
		for _, p := range paths {
			if err := s.sendPath(id, p); err != nil {
				why = filepath.Base(p) + ": " + err.Error()
				log.Println("send to phone:", err)
			} else {
				sent++
			}
		}
		if why == "" {
			s.p.Notify("Sent " + count(sent) + " to " + name + ". Look in Downloads, Phone Remote.")
		} else {
			s.p.Notify("Sent " + itoa(sent) + " of " + count(len(paths)) + " to " + name + ". Open Phone Remote to retry. " + why)
		}
	}()
}

func (s *server) sendPath(id, p string) error {
	h, err := os.Open(p)
	if err != nil {
		return errUnreadable
	}
	defer h.Close()
	i, err := h.Stat()
	if err != nil || !i.Mode().IsRegular() {
		return errUnreadable
	}
	return s.sendToPhone(id, filepath.Base(p), i.Size(), i.ModTime().Unix(), h, p, "")
}
