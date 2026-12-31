package main

import (
	"errors"
	"os"
	"path/filepath"
	"runtime"
	"strings"
	"sync"
	"time"
	"unsafe"

	"golang.org/x/sys/windows"
)

// Windows keeps the notifications of the last days in a small database. Reading it is the only way for a
// program that is not from the Store. It is opened for reading only.
var (
	sqlite     = windows.NewLazySystemDLL("winsqlite3.dll")
	pSqlOpen   = sqlite.NewProc("sqlite3_open_v2")
	pSqlClose  = sqlite.NewProc("sqlite3_close")
	pSqlWait   = sqlite.NewProc("sqlite3_busy_timeout")
	pSqlPrep   = sqlite.NewProc("sqlite3_prepare_v2")
	pSqlBind   = sqlite.NewProc("sqlite3_bind_int64")
	pSqlStep   = sqlite.NewProc("sqlite3_step")
	pSqlInt    = sqlite.NewProc("sqlite3_column_int64")
	pSqlBlob   = sqlite.NewProc("sqlite3_column_blob")
	pSqlBytes  = sqlite.NewProc("sqlite3_column_bytes")
	pSqlFinish = sqlite.NewProc("sqlite3_finalize")
	pItemFrom  = shell32.NewProc("SHCreateItemFromParsingName")
	iidItem    = windows.GUID{Data1: 0x43826D1E, Data2: 0xE718, Data3: 0x42EE, Data4: [8]byte{0xBC, 0x55, 0xA1, 0xE2, 0x61, 0xC3, 0x7B, 0xFE}}
	noteApps   sync.Map
)

func notesFile() string {
	return filepath.Join(os.Getenv("LOCALAPPDATA"), "Microsoft", "Windows", "Notifications", "wpndatabase.db")
}

// Notes returns what came after the number, oldest first, and the newest number. With -1 only the number.
func (w *win) Notes(after int64) ([]pcNote, int64, error) { return readNotes(notesFile(), after) }

func readNotes(file string, after int64) (out []pcNote, last int64, err error) {
	if pSqlOpen.Find() != nil {
		return nil, 0, errors.New("no database program in this Windows")
	}
	if _, err := os.Stat(file); err != nil {
		return nil, 0, err
	}
	runtime.LockOSThread()
	defer runtime.UnlockOSThread()
	var db uintptr
	name := append([]byte(file), 0)
	defer runtime.KeepAlive(name)
	if r, _, _ := pSqlOpen.Call(ptr(&name[0]), ptr(&db), 1, 0); r != 0 {
		pSqlClose.Call(db)
		return nil, 0, errors.New("the list of notifications did not open")
	}
	defer pSqlClose.Call(db)
	pSqlWait.Call(db, 1000)
	query := func(q string, arg int64, row func(st uintptr)) bool {
		var st uintptr
		text := append([]byte(q), 0)
		defer runtime.KeepAlive(text)
		if r, _, _ := pSqlPrep.Call(db, ptr(&text[0]), ^uintptr(0), ptr(&st), 0); r != 0 {
			return false
		}
		defer pSqlFinish.Call(st)
		if arg >= 0 {
			pSqlBind.Call(st, 1, uintptr(arg))
		}
		for {
			switch r, _, _ := pSqlStep.Call(st); r {
			case 100:
				row(st)
			case 101:
				return true
			default:
				return false
			}
		}
	}
	num := func(st uintptr, c int) int64 { v, _, _ := pSqlInt.Call(st, uintptr(c)); return int64(v) }
	blob := func(st uintptr, c int) []byte {
		p, _, _ := pSqlBlob.Call(st, uintptr(c))
		n, _, _ := pSqlBytes.Call(st, uintptr(c))
		if p == 0 || int32(n) <= 0 || n > 1<<20 {
			return nil
		}
		return append([]byte{}, unsafe.Slice((*byte)(at(p)), int(n))...)
	}
	bad := errors.New("the list of notifications has another form")
	if !query(`SELECT COALESCE(MAX("Order"),0) FROM Notification`, -1, func(st uintptr) { last = num(st, 0) }) {
		return nil, 0, bad
	}
	if after < 0 || last <= after {
		return nil, last, nil
	}
	ok := query(`SELECT n."Order", n.ArrivalTime, h.PrimaryId, n.Payload FROM Notification n LEFT JOIN NotificationHandler h ON h.RecordId = n.HandlerId WHERE n."Order" > ? AND n.Type = 'toast' ORDER BY n."Order" LIMIT 100`, after, func(st uintptr) {
		id := num(st, 0)
		last = max(last, id)
		app := string(blob(st, 2))
		if strings.Contains(app, "PhoneRemote") || strings.Contains(app, "Phone Remote") {
			return // its own messages
		}
		title, text := toastText(blob(st, 3))
		if title == "" {
			return
		}
		ft := num(st, 1)
		when := time.Unix(0, (ft-116444736000000000)*100)
		out = append(out, pcNote{ID: id, At: when, App: noteApp(app), Title: title, Text: text})
	})
	if !ok {
		return nil, last, bad
	}
	return out, last, nil
}

// noteApp is the name the Start menu shows for a program's number.
func noteApp(id string) string {
	if v, ok := noteApps.Load(id); ok {
		return v.(string)
	}
	name := ""
	if r, _, _ := pCoInit.Call(0, 0); int32(r) >= 0 {
		defer pCoUninit.Call()
	}
	var it, s uintptr
	path, err := windows.UTF16FromString(`shell:AppsFolder\` + id)
	if err != nil {
		return plainApp(id)
	}
	defer runtime.KeepAlive(path)
	if r, _, _ := pItemFrom.Call(ptr(&path[0]), 0, ptr(&iidItem), ptr(&it)); int32(r) >= 0 && it != 0 {
		if com(it, 5, 0, ptr(&s)) >= 0 && s != 0 { // GetDisplayName
			name = windows.UTF16PtrToString((*uint16)(at(s)))
			windows.CoTaskMemFree(at(s))
		}
		unref(it)
	}
	if name == "" {
		name = plainApp(id)
	}
	noteApps.Store(id, name)
	return name
}
