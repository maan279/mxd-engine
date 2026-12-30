package main

import (
	"bytes"
	"errors"
	"io"
	"strings"
	"testing"
	"time"
)

func within(t *testing.T, what string, c <-chan string) string {
	t.Helper()
	select {
	case s := <-c:
		return s
	case <-time.After(5 * time.Second):
		t.Fatal("waited too long: " + what)
		return ""
	}
}

func follow(h *holders, back func(string) error) <-chan string {
	c := make(chan string, 1)
	go func() { c <- h.follow(back) }()
	return c
}

func TestStopIsNotMistakenForAKill(t *testing.T) {
	for range 50 {
		h := newHolders()
		h.add(strings.NewReader("app 12\nstop\n"), func() {})
		got := within(t, "stop", follow(h, func(string) error { return errors.New("brought back") }))
		if got != "the user stopped the engine" {
			t.Fatal(got)
		}
	}
}

func TestKilledAppIsBroughtBack(t *testing.T) {
	h := newHolders()
	h.add(strings.NewReader("app 12\n"), func() {})
	r, w := io.Pipe()
	calls := 0
	end := follow(h, func(pid string) error {
		if calls++; calls > 1 {
			return errors.New("second")
		}
		if pid != "12" {
			t.Errorf("pid %q", pid)
		}
		h.add(r, func() {})
		return nil
	})
	select {
	case s := <-end:
		t.Fatal("ended although the app came back: " + s)
	case <-time.After(200 * time.Millisecond):
	}
	w.Close()
	if s := within(t, "second kill", end); s != "second" {
		t.Fatal(s)
	}
}

func TestCrashingAppIsGivenUp(t *testing.T) {
	h, n := newHolders(), 0
	h.add(strings.NewReader(""), func() {})
	s := within(t, "giving up", follow(h, func(string) error { n++; h.add(strings.NewReader(""), func() {}); return nil }))
	if s != "the app keeps going away" || n != maxComeBacks {
		t.Fatal(s, n)
	}
}

func TestAttach(t *testing.T) {
	dir := t.TempDir()
	if code := attachNative(dir, strings.NewReader(""), io.Discard); code != 3 {
		t.Fatal("no engine, but code", code)
	}
	h := newHolders()
	l, err := listenForApp(dir, h)
	if err != nil {
		t.Fatal(err)
	}
	defer l.Close()
	in, app := io.Pipe()
	var out bytes.Buffer
	done := make(chan string, 1)
	go func() { attachNative(dir, in, &out); done <- out.String() }()
	io.WriteString(app, "app 34\n")
	for i := 0; !h.held() && i < 100; i++ {
		time.Sleep(10 * time.Millisecond)
	}
	if !h.held() {
		t.Fatal("not held")
	}
	app.Close()
	if s := within(t, "attach to end", done); s != "attached\n" {
		t.Fatalf("%q", s)
	}
	if s := within(t, "lost", follow(h, func(pid string) error { return errors.New("lost " + pid) })); s != "lost 34" {
		t.Fatal(s)
	}
}

func TestAppOf(t *testing.T) {
	if a := appOf("/data/user/10/dev.mxd.engine/files/engine"); a == nil || *a != (app{"10", "dev.mxd.engine"}) {
		t.Error(a)
	}
	if a := appOf("/data/data/dev.mxd.engine/files/engine"); a == nil || a.user != "0" {
		t.Error(a)
	}
	if appOf("/data/mxd") != nil {
		t.Error("a test folder is not an app")
	}
}

func TestStoppedOnPurpose(t *testing.T) {
	pkg := func(s string) string {
		return "    User 0: ceDataInode=1 " + s + " enabled=0\n    User 0:\n      x\n"
	}
	running := pkg("installed=true hidden=false stopped=false")
	exit := func(pid, why string) string {
		return "  timestamp=2026-12-30 15:29:47.157 pid=" + pid + " realUid=1\n  process=a reason=1 (X) subreason=2 (" + why + ") status=0\n"
	}
	for name, c := range map[string]struct {
		pkg, exits string
		want       bool
	}{
		"swiped on Infinix":         {running, exit("7", "Swipe-up clean"), false},
		"no record":                 {running, "", false},
		"force-stopped":             {pkg("installed=true stopped=true"), "", true},
		"removed":                   {"", "", true},
		"removed for this user":     {pkg("installed=false stopped=false"), "", true},
		"stopped in active apps":    {running, exit("7", "STOP APP"), true},
		"an earlier process's stop": {running, exit("7", "Swipe-up clean") + exit("5", "FORCE STOP"), false},
	} {
		if got := stoppedOnPurpose(c.pkg, c.exits, "0", "7"); got != c.want {
			t.Errorf("%s: %v", name, got)
		}
	}
}
