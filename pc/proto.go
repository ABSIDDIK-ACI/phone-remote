package main

// Encrypted link between phone and PC. The same bytes run over TCP and Bluetooth RFCOMM.
// Handshake: ephemeral P-256 ECDH mixed with a pre-shared key (the pairing code, or the
// per-phone key issued at pairing), key confirmation in both directions, then AES-256-GCM.
import (
	"crypto/aes"
	"crypto/cipher"
	"crypto/ecdh"
	"crypto/hkdf"
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"encoding/binary"
	"encoding/json"
	"errors"
	"io"
	"sync"
)

const (
	magic      = "PRM1"
	maxFrame   = 64 << 10
	helloLen   = 4 + 1 + 16 + 32 + 65
	modePair   = 0
	modeDevice = 1
)

func writeFrame(w io.Writer, b []byte) error {
	buf := make([]byte, 4+len(b))
	binary.BigEndian.PutUint32(buf, uint32(len(b)))
	copy(buf[4:], b)
	_, err := w.Write(buf)
	return err
}

func readFrame(r io.Reader, max uint32) ([]byte, error) {
	var h [4]byte
	if _, err := io.ReadFull(r, h[:]); err != nil {
		return nil, err
	}
	n := binary.BigEndian.Uint32(h[:])
	if n > max {
		return nil, errors.New("frame too large")
	}
	b := make([]byte, n)
	_, err := io.ReadFull(r, b)
	return b, err
}

type secureConn struct {
	rw       io.ReadWriteCloser
	enc, dec cipher.AEAD
	wmu      sync.Mutex
	wn, rn   uint64
}

func nonce(n uint64) []byte {
	b := make([]byte, 12)
	binary.BigEndian.PutUint64(b[4:], n)
	return b
}

func (c *secureConn) send(v any) error {
	p, err := json.Marshal(v)
	if err != nil {
		return err
	}
	return c.sendRaw(p)
}

func (c *secureConn) sendRaw(p []byte) error {
	c.wmu.Lock()
	defer c.wmu.Unlock()
	ct := c.enc.Seal(nil, nonce(c.wn), p, nil)
	c.wn++
	return writeFrame(c.rw, ct)
}

func (c *secureConn) recv() ([]byte, error) {
	f, err := readFrame(c.rw, maxFrame)
	if err != nil {
		return nil, err
	}
	p, err := c.dec.Open(nil, nonce(c.rn), f, nil)
	c.rn++
	return p, err
}

func gcm(key []byte) cipher.AEAD {
	b, err := aes.NewCipher(key)
	if err != nil {
		panic(err)
	}
	g, err := cipher.NewGCM(b)
	if err != nil {
		panic(err)
	}
	return g
}

func randBytes(n int) []byte {
	b := make([]byte, n)
	if _, err := rand.Read(b); err != nil {
		panic(err)
	}
	return b
}

func mac(key []byte, s string) []byte {
	h := hmac.New(sha256.New, key)
	h.Write([]byte(s))
	return h.Sum(nil)
}

// pairKey turns the 100-bit code shown on the PC into a pre-shared key.
func pairKey(code string) []byte {
	k, err := hkdf.Key(sha256.New, []byte(code), []byte("phone-remote pair"), "psk", 32)
	if err != nil {
		panic(err)
	}
	return k
}

// serverHandshake asks lookup for the pre-shared key; nil refuses the phone.
func serverHandshake(rw io.ReadWriteCloser, lookup func(mode byte, id [16]byte) []byte) (*secureConn, byte, [16]byte, error) {
	var id [16]byte
	fail := func(err error) (*secureConn, byte, [16]byte, error) { return nil, 0, id, err }
	hello, err := readFrame(rw, helloLen)
	if err != nil {
		return fail(err)
	}
	if len(hello) != helloLen || string(hello[:4]) != magic {
		return fail(errors.New("not a Phone Remote client"))
	}
	mode := hello[4]
	copy(id[:], hello[5:21])
	psk := lookup(mode, id)
	if psk == nil {
		writeFrame(rw, append([]byte(magic), 1))
		return fail(errors.New("unknown phone or expired code"))
	}
	peer, err := ecdh.P256().NewPublicKey(hello[53:])
	if err != nil {
		return fail(err)
	}
	priv, err := ecdh.P256().GenerateKey(rand.Reader)
	if err != nil {
		return fail(err)
	}
	shared, err := priv.ECDH(peer)
	if err != nil {
		return fail(err)
	}
	reply := append([]byte(magic), 0)
	reply = append(reply, randBytes(32)...)
	reply = append(reply, priv.PublicKey().Bytes()...)
	th := sha256.Sum256(append(append([]byte{}, hello...), reply...))
	okm, err := hkdf.Key(sha256.New, append(shared, psk...), th[:], "phone-remote v1", 128)
	if err != nil {
		return fail(err)
	}
	if err := writeFrame(rw, append(reply, mac(okm[64:96], "server")...)); err != nil {
		return fail(err)
	}
	cm, err := readFrame(rw, 32)
	if err != nil {
		return fail(err)
	}
	if !hmac.Equal(cm, mac(okm[96:], "client")) {
		return fail(errors.New("phone failed the key check"))
	}
	return &secureConn{rw: rw, dec: gcm(okm[:32]), enc: gcm(okm[32:64])}, mode, id, nil
}
