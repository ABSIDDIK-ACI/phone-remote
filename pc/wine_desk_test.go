//go:build !windows

package main

import (
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"os"
	"testing"
	"time"
)

// Used by tests/wine_desk.sh: a phone on the Windows program takes the mouse to the other PC and stays.
func TestHopPhone(t *testing.T) {
	code, addr := os.Getenv("PR_CODE"), os.Getenv("PR_ADDR")
	if code == "" {
		t.Skip("only with tests/wine_desk.sh")
	}
	join := func(mode byte, id [16]byte, key []byte) *secureConn {
		rw, err := dialPC(addr)
		if err != nil {
			t.Fatal(err)
		}
		c, err := clientHandshake(rw, mode, id, key)
		if err != nil {
			t.Fatal(err)
		}
		return c
	}
	c := join(modePair, [16]byte{}, pairKey(code))
	c.send(map[string]any{"t": "pair", "s": "Test phone"})
	b, _ := c.recv()
	var r struct{ ID, Key string }
	json.Unmarshal(b, &r)
	c.rw.Close()
	key, _ := base64.StdEncoding.DecodeString(r.Key)
	var id [16]byte
	hex.Decode(id[:], []byte(r.ID))
	c = join(modeDevice, id, key)
	c.send(map[string]any{"t": "hop", "s": os.Getenv("PR_HOP")})
	go func() {
		for {
			b, err := c.recv()
			if err != nil {
				return
			}
			var m struct{ T, S, At string }
			json.Unmarshal(b, &m)
			t.Log(m)
		}
	}()
	time.Sleep(700 * time.Millisecond)
	c.send(map[string]any{"t": "mv", "x": 7, "y": 7})
	time.Sleep(1300 * time.Millisecond)
}
