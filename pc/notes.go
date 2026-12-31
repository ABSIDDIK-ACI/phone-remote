package main

// Notifications of Windows on the phone. A phone gets them only after it asked, over a local connection.
import (
	"bytes"
	"encoding/xml"
	"log"
	"strconv"
	"strings"
	"time"
)

type pcNote struct {
	ID    int64
	At    time.Time
	App   string
	Title string
	Text  string
}

const (
	noteReplay = 10        // how many missed ones a phone gets when it comes back
	noteAge    = time.Hour // and how old they may be
)

var notesEvery = 2 * time.Second

// startNotes answers the phone that wants notifications. seen is the last one it got.
func (s *server) startNotes(ses *session, on bool, seen string) {
	if s.owners != nil || on && ses.via == viaInternet {
		return
	}
	s.mu.Lock()
	ses.notes = false
	s.mu.Unlock()
	if !on {
		return
	}
	_, last, err := s.p.Notes(-1)
	if err != nil {
		log.Println("notifications:", err)
		ses.c.send(map[string]any{"t": "notes", "s": "Windows on this PC does not let Phone Remote read its notifications."})
		return
	}
	from := last
	if n, err := strconv.ParseInt(seen, 10, 64); err == nil && n >= 0 && n < last {
		from = n
	}
	s.mu.Lock()
	ses.notes, ses.noted = true, from
	ses.noteFrom = time.Now()
	s.mu.Unlock()
	ses.c.send(map[string]any{"t": "notes", "ok": true, "id": strconv.FormatInt(last, 10)})
}

func (s *server) watchNotes() {
	for ; ; time.Sleep(notesEvery) {
		s.passNotes()
	}
}

func (s *server) passNotes() {
	type one struct {
		ses  *session
		from int64
		at   time.Time
	}
	locked := s.p.Locked() == 1
	s.mu.Lock()
	var l []one
	low := int64(-1)
	for _, d := range s.cfg.Devices {
		// a locked PC keeps its messages from phones that cannot unlock it
		if ses := d.session; ses != nil && ses.notes && !(locked && len(d.Sealed) == 0) {
			l = append(l, one{ses, ses.noted, ses.noteFrom})
			if low < 0 || ses.noted < low {
				low = ses.noted
			}
		}
	}
	s.mu.Unlock()
	if len(l) == 0 {
		return
	}
	news, last, err := s.p.Notes(low)
	if err != nil {
		return // the next round tries again
	}
	for _, o := range l {
		var out []pcNote
		for _, n := range news {
			if n.ID > o.from && (n.At.After(o.at) || time.Since(n.At) < noteAge) {
				out = append(out, n)
			}
		}
		if len(out) > noteReplay {
			out = out[len(out)-noteReplay:]
		}
		for _, n := range out {
			o.ses.c.send(map[string]any{"t": "toast", "id": strconv.FormatInt(n.ID, 10), "a": short(n.App, 60), "n": short(n.Title, 120), "x": short(n.Text, 600)})
		}
		s.mu.Lock()
		if last < o.ses.noted || len(news) > 0 { // smaller when Windows started its list again
			o.ses.noted = last
		}
		s.mu.Unlock()
	}
}

// toastText takes the words out of a notification: the first line is the title.
func toastText(payload []byte) (title, text string) {
	d := xml.NewDecoder(bytes.NewReader(payload))
	d.Strict = false
	var lines []string
	in, take := false, false
	var cur strings.Builder
	for {
		t, err := d.Token()
		if err != nil {
			break
		}
		switch t := t.(type) {
		case xml.StartElement:
			switch t.Name.Local {
			case "binding":
				in = len(lines) == 0
			case "text":
				take = in
				for _, a := range t.Attr {
					if a.Name.Local == "placement" && a.Value == "attribution" {
						take = false
					}
				}
				cur.Reset()
			}
		case xml.CharData:
			if take {
				cur.Write(t)
			}
		case xml.EndElement:
			switch t.Name.Local {
			case "binding":
				in = false
			case "text":
				if s := strings.TrimSpace(cur.String()); take && s != "" && !strings.HasPrefix(s, "ms-resource:") {
					lines = append(lines, s)
				}
				take = false
			}
		}
	}
	if len(lines) == 0 {
		return "", ""
	}
	return lines[0], strings.Join(lines[1:], "\n")
}

// plainApp makes a readable name from a program's number, such as Microsoft.WindowsStore_8wekyb!App.
func plainApp(id string) string {
	id, _, _ = strings.Cut(id, "!")
	id = id[strings.LastIndexAny(id, `\\/`)+1:]
	id, _, _ = strings.Cut(id, "_")
	id = strings.TrimSuffix(strings.TrimSuffix(id, ".exe"), ".EXE")
	if p := strings.Split(id, "."); len(p) > 1 && len(p[len(p)-1]) > 3 {
		id = p[len(p)-1]
	}
	if id == "" {
		return "Windows"
	}
	return id
}
