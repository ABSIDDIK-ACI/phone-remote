//go:build !windows

package main

import (
	"strings"
	"testing"
	"time"
)

func TestAway(t *testing.T) {
	awayEvery = time.Hour
	f := &fake{}
	s, err := newServer(f, t.TempDir(), 0)
	if err != nil {
		t.Fatal(err)
	}
	near := map[string]int{"A": 0, "B": -1}
	f.near = func(b string) int { return near[b] }
	a, b := &device{ID: "a", BT: "A"}, &device{ID: "b", BT: "B"}
	s.cfg.Devices = []*device{a, b, {ID: "c"}}
	if s.setAway("c", true) == nil {
		t.Error("a phone never seen over Bluetooth cannot be used")
	}
	if s.awayStep() {
		t.Error("locked while off")
	}
	if s.setAway("a", true) != nil {
		t.Fatal("not switched on")
	}
	step := func(what string, want ...bool) {
		t.Helper()
		for i, w := range want {
			if s.awayStep() != w {
				t.Error(what, i)
			}
		}
	}
	step("never seen", false, false, false, false, false)
	near["A"] = 1
	step("here", false)
	near["A"] = 0
	step("left", false, false, true, false, false, false, false)
	near["A"] = 1
	step("back", false)
	near["A"] = 0
	step("short gap", false, false)
	near["A"] = -1
	step("Bluetooth off", false)
	near["A"] = 0
	step("counts anew", false, false, true)
	// locked and opened again without the phone
	near["A"] = 1
	step("back again", false)
	f.locked.Store(1)
	near["A"] = 0
	step("locked", false, false, false, false)
	f.locked.Store(0)
	step("opened by hand", false, false, false, false, false)
	// in use on the same network, or over the internet from far away
	near["A"] = 1
	step("here", false)
	near["A"] = 0
	a.session = &session{via: "Wi-Fi"}
	step("in use", false, false, false, false)
	a.session = &session{via: "Bluetooth"}
	step("in use", false)
	a.session = &session{via: viaInternet}
	step("gone, over the internet", false, false, true)
	a.session = nil
	// the other person is still here
	s.setAway("b", true)
	near["A"], near["B"] = 1, 1
	step("both", false)
	near["A"] = 0
	step("one stays", false, false, false, false)
	near["B"] = 0
	step("both left", false, false, true)
}

func TestShort(t *testing.T) {
	if short("abc", 3) != "abc" || short("আমার সোনার", 4) != "আমা…" || !strings.HasSuffix(short(strings.Repeat("x", 500), 100), "…") {
		t.Error("short")
	}
	for _, m := range macs() {
		if len(m) != 17 {
			t.Error(m)
		}
	}
}

func TestToast(t *testing.T) {
	for _, c := range [][3]string{
		{`<toast launch="a&b=1"><visual><binding template="ToastGeneric"><text hint-maxLines="1">Rahim</text><text>আসছি &amp; নিয়ে আসছি</text><text placement="attribution">via Chrome</text></binding></visual><actions><action content="Reply"/></actions></toast>`, "Rahim", "আসছি & নিয়ে আসছি"},
		{`<?xml version="1.0"?><toast><visual><binding template="ToastText02"><text id="1">One</text><text id="2">Two</text></binding><binding template="x"><text>Again</text></binding></visual></toast>`, "One", "Two"},
		{`<toast><visual><binding><text>ms-resource:abc</text><text> </text></binding></visual></toast>`, "", ""},
		{`not xml`, "", ""},
		{`<toast><visual><binding><group><subgroup><text>In a group</text></subgroup></group></binding>`, "In a group", ""},
	} {
		if a, b := toastText([]byte(c[0])); a != c[1] || b != c[2] {
			t.Errorf("%q %q", a, b)
		}
	}
	for a, b := range map[string]string{"Microsoft.WindowsStore_8wekyb3d8bbwe!App": "WindowsStore", "MSTeams_8wekyb3d8bbwe!MSTeams": "MSTeams", "Chrome": "Chrome", `{6D809377}\Zoom\Zoom.exe`: "Zoom", "": "Windows"} {
		if plainApp(a) != b {
			t.Error(a, plainApp(a))
		}
	}
}
