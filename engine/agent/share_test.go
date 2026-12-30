package main

import (
	"errors"
	"os"
	"path/filepath"
	"runtime"
	"syscall"
	"testing"

	"golang.org/x/sys/unix"
)

func TestOnlyPhoneStorageIsShared(t *testing.T) {
	for path, ok := range map[string]bool{
		"/mnt/user/0/emulated/0/MXD":          true,
		"/mnt/user/0/emulated/0/My files/a.b": true,
		"/mnt/user/0/1A2B-3C4D/Music":         true,
		"/mnt/user/0/emulated/0/../../..":     false,
		"/mnt/user/0/emulated/0/a/../b":       false,
		"/mnt/user/0/emulated/0x":             false,
		"/data/data/com.termux":               false,
		"/":                                   false,
		"":                                    false,
	} {
		if err := (PhoneFolder{Path: path}).check(); (err == nil) != ok {
			t.Errorf("%q: %v", path, err)
		}
	}
}

// Needs root and a mount namespace of its own: build with `go test -c`, then as root
// MXD_SHARE_TEST=/mnt/user/0/emulated/0/SOME-NEW-FOLDER unshare -m ./agent.test -test.run Share
func TestShareForReal(t *testing.T) {
	base := os.Getenv("MXD_SHARE_TEST")
	if base == "" {
		t.Skip("MXD_SHARE_TEST is not set")
	}
	if err := unix.Mount("", "/", "", unix.MS_REC|unix.MS_SLAVE, ""); err != nil {
		t.Fatal(err)
	}
	must := func(err error) {
		t.Helper()
		if err != nil {
			t.Fatal(err)
		}
	}
	is := func(err error, want syscall.Errno) {
		t.Helper()
		if !errors.Is(err, want) {
			t.Errorf("got %v, want %v", err, want)
		}
	}
	must(os.Mkdir(base, 0o755))
	defer os.RemoveAll(base)
	a, b := base+"/a", base+"/b"
	must(os.Mkdir(a, 0o755))
	must(os.Mkdir(b, 0o755))
	must(os.WriteFile(a+"/old.txt", []byte("old"), 0o644))

	work := "/mnt/appfuse" // any folder that every user can reach; covered only for this test
	must(unix.Mount("work", work, "tmpfs", 0, "mode=755"))
	defer unix.Unmount(work, unix.MNT_DETACH)
	p := work + "/phone"
	s, err := startPhoneShare(work+"/share", p)
	must(err)
	defer unix.Unmount(p, unix.MNT_DETACH)

	_, err = os.Stat(p + "/SHARING IS OFF.txt")
	must(err)
	is(os.WriteFile(p+"/x", nil, 0o644), syscall.EROFS)

	s.apply(PhoneFolder{Path: a, ReadOnly: true})
	got, err := os.ReadFile(p + "/old.txt")
	must(err)
	if string(got) != "old" {
		t.Errorf("read %q", got)
	}
	is(os.WriteFile(p+"/x", nil, 0o644), syscall.EROFS)
	is(os.Remove(p+"/old.txt"), syscall.EROFS)
	is(os.Mkdir(p+"/d", 0o755), syscall.EROFS)
	is(os.Rename(p+"/old.txt", p+"/n"), syscall.EROFS)
	is(os.Truncate(p+"/old.txt", 0), syscall.EROFS)

	s.apply(PhoneFolder{Path: a})
	open, err := os.Create(p + "/new.txt")
	must(err)
	_, err = open.WriteString("one")
	must(err)
	// As a user that Android's storage refuses.
	for _, uid := range []int{999, 65534} {
		func() {
			done := make(chan error)
			go func() {
				// The thread is not given back, so the changed user ends with it.
				runtime.LockOSThread()
				unix.Setgroups(nil)
				if _, _, e := syscall.RawSyscall(syscall.SYS_SETRESGID, uintptr(uid), uintptr(uid), uintptr(uid)); e != 0 {
					done <- e
					return
				}
				if _, _, e := syscall.RawSyscall(syscall.SYS_SETRESUID, uintptr(uid), uintptr(uid), uintptr(uid)); e != 0 {
					done <- e
					return
				}
				d := filepath.Join(p, "sub", "dir")
				err := os.MkdirAll(d, 0o700)
				if err == nil {
					err = os.WriteFile(d+"/f", []byte("by user"), 0o600)
				}
				if err == nil {
					err = os.Chown(d+"/f", uid, uid)
				}
				var st unix.Stat_t
				if err == nil {
					err = unix.Stat(d+"/f", &st)
				}
				if err == nil && int(st.Uid) != uid {
					err = errors.New("not shown as the owner")
				}
				if err == nil {
					err = unix.Access(d+"/f", unix.R_OK|unix.W_OK|unix.X_OK)
				}
				if err == nil {
					err = os.Rename(d+"/f", p+"/moved")
				}
				if err == nil {
					err = os.RemoveAll(p + "/sub")
				}
				done <- err
			}()
			if err := <-done; err != nil {
				t.Errorf("user %d: %v", uid, err)
			}
		}()
	}
	if got, _ := os.ReadFile(a + "/moved"); string(got) != "by user" {
		t.Errorf("the phone sees %q", got)
	}
	is(os.Symlink("/etc", p+"/link"), syscall.EPERM)

	// Files left open lose their access with the setting.
	s.apply(PhoneFolder{Path: a, ReadOnly: true})
	_, err = open.WriteString("two")
	is(err, syscall.EROFS)
	s.apply(PhoneFolder{Path: b})
	_, err = open.WriteString("two")
	is(err, syscall.ESTALE)
	open.Close()
	if _, err := os.Stat(p + "/old.txt"); !os.IsNotExist(err) {
		t.Errorf("the first folder is still there: %v", err)
	}

	// A folder that is deleted and made again.
	must(os.Remove(b))
	s.apply(PhoneFolder{Path: b})
	_, err = os.Stat(p + "/SHARING IS OFF.txt")
	must(err)
	must(os.Mkdir(b, 0o755))
	s.apply(PhoneFolder{Path: b})
	must(os.WriteFile(p+"/again", nil, 0o644))
	s.apply(PhoneFolder{})
	is(os.WriteFile(p+"/again", nil, 0o644), syscall.EROFS)
	if got, _ := os.ReadFile(a + "/new.txt"); string(got) != "one" {
		t.Errorf("new.txt holds %q", got)
	}
}
