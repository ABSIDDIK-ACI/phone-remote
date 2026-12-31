package main

import (
	"os"
	"testing"
)

func TestVolume(t *testing.T) {
	w := &win{}
	if _, _, err := w.Volume(); err != nil {
		t.Skip(err)
	}
	for _, n := range []int{0, 37, 100, 62} {
		if err := w.SetVolume(n); err != nil {
			w.SetMute(true)
			if _, q, _ := w.Volume(); !q {
				t.Error("not muted")
			}
			t.Skip(err) // Wine has no percent scale
		}
		if v, _, err := w.Volume(); v != n || err != nil {
			t.Error(n, v, err)
		}
	}
	w.SetMute(true)
	if _, q, _ := w.Volume(); !q {
		t.Error("not muted")
	}
	w.SetVolume(50)
	if _, q, _ := w.Volume(); q {
		t.Error("still muted")
	}
}

func TestArmed(t *testing.T) {
	l := "HID-compliant mouse\r\nIntel(R) Ethernet Connection (2) I219-V\r\n\r\n"
	if !armed(l, "Intel(R) Ethernet Connection (2) I219-V") || armed(l, "Realtek PCIe GbE") || armed("NONE\r\n", "") {
		t.Error("armed")
	}
	if n := (&win{}).Near("AA:BB:CC:DD:EE:FF"); n != -1 {
		t.Error("no Bluetooth here, yet it says", n)
	}
	if b, _ := (&win{}).Battery(); b < -1 || b > 100 {
		t.Error("battery", b)
	}
}

// The file is made by tests/notes_db.py in the form Windows uses.
func TestNotes(t *testing.T) {
	f := os.Getenv("PR_NOTES_DB")
	if f == "" {
		t.Skip()
	}
	l, last, err := readNotes(f, -1)
	if err != nil || len(l) != 0 || last != 5 {
		t.Fatal(l, last, err)
	}
	l, last, err = readNotes(f, 1)
	if err != nil || last != 5 || len(l) != 2 || l[0].Title != "Rahim" || l[0].Text != "আসছি" || l[0].App != "MSTeams" || l[0].At.Year() != 2026 || l[1].ID != 5 {
		t.Fatal(l, last, err)
	}
	if _, _, err := readNotes(f+"x", 1); err == nil {
		t.Error("no file")
	}
}
