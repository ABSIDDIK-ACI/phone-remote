package main

import (
	"os"
	"sync/atomic"
	"testing"
	"time"
)

func TestLockInput(t *testing.T) {
	me, _ := os.Executable()
	pipe := lockPipe(sessionID()) + "-test"
	var locked atomic.Bool
	locked.Store(true)
	go serveLock("", pipe, me, mySID(), locked.Load)
	time.Sleep(300 * time.Millisecond)
	// Wine hands the first caller to an instance nobody serves, so this one comes first.
	if _, err := dialLock(pipe, true); err == nil {
		t.Error("a pipe that Windows does not own was trusted")
	}
	c, err := dialLock(pipe, false)
	if err != nil {
		t.Fatal(err)
	}
	lockScreen.set(c)
	go lockScreen.tillGone(c)
	w := &win{}
	a := cursor()
	w.Move(30, 20)
	time.Sleep(300 * time.Millisecond)
	if cursor() == a || !lockScreen.ready() {
		t.Error("nothing moved on the lock screen")
	}
	locked.Store(false) // a permission question could be there now
	a = cursor()
	w.Move(40, 40)
	time.Sleep(300 * time.Millisecond)
	if cursor() != a {
		t.Error("input got through although the PC is not locked")
	}
	if lockScreen.ready() {
		t.Error("the link stayed")
	}
	w.Move(10, 10) // the normal way again
	time.Sleep(200 * time.Millisecond)
	if cursor() == a {
		t.Error("no fallback")
	}
	sid := "S-1-5-21-1-2-3-1001"
	if allowed(lockKey, sid) || setAllowed(lockKey, sid, true) != nil || !allowed(lockKey, sid) || inputAllowed(sid) || setAllowed(lockKey, sid, false) != nil || allowed(lockKey, sid) {
		t.Error("the setting")
	}
}
