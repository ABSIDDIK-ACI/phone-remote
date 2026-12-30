package main

import (
	"io/fs"
	"os"
	"path/filepath"
	"syscall"

	"golang.org/x/sys/windows"
)

var folderNames = []struct {
	name string
	id   *windows.KNOWNFOLDERID
}{{"Desktop", windows.FOLDERID_Desktop}, {"Documents", windows.FOLDERID_Documents}, {"Downloads", windows.FOLDERID_Downloads},
	{"Pictures", windows.FOLDERID_Pictures}, {"Videos", windows.FOLDERID_Videos}, {"Music", windows.FOLDERID_Music}}

// Places are the user's own folders, then the drives.
func (w *win) Places() []fentry {
	out := []fentry{}
	for _, f := range folderNames {
		if p, err := windows.KnownFolderPath(f.id, 0); err == nil && filepath.VolumeName(p) != "" && p[0] != '\\' {
			out = append(out, fentry{Name: f.name, Dir: true, Path: p})
		}
	}
	mask, _ := windows.GetLogicalDrives()
	for i := 0; i < 26; i++ {
		if mask&(1<<i) == 0 {
			continue
		}
		root := string(rune('A'+i)) + `:\`
		p, _ := windows.UTF16PtrFromString(root)
		kind := "Drive "
		switch windows.GetDriveType(p) {
		case windows.DRIVE_REMOVABLE:
			kind = "USB drive "
		case windows.DRIVE_REMOTE:
			kind = "Network drive "
		case windows.DRIVE_CDROM:
			kind = "Disc "
		}
		out = append(out, fentry{Name: kind + root[:2], Dir: true, Path: root})
	}
	return out
}

func (w *win) SaveDir() string {
	d, err := windows.KnownFolderPath(windows.FOLDERID_Downloads, 0)
	if err != nil {
		d = filepath.Join(os.Getenv("USERPROFILE"), "Downloads")
	}
	return filepath.Join(d, "Phone Remote")
}

func (s *server) openSaved() error {
	d := s.p.SaveDir()
	if err := os.MkdirAll(d, 0700); err != nil {
		return err
	}
	return shellOpen(d, "")
}

func hiddenFile(_ string, i fs.FileInfo) bool {
	a, ok := i.Sys().(*syscall.Win32FileAttributeData)
	return ok && a.FileAttributes&(windows.FILE_ATTRIBUTE_HIDDEN|windows.FILE_ATTRIBUTE_SYSTEM) != 0
}
