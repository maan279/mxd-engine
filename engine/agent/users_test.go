package main

import (
	"encoding/json"
	"fmt"
	"os"
	"testing"

	"golang.org/x/sys/unix"
)

func filterOf(t *testing.T, s string) map[string]any {
	var m map[string]any
	if err := json.Unmarshal([]byte(s), &m); err != nil {
		t.Fatal(err)
	}
	askAboutSockets(m)
	return m
}

func actionsFor(s map[string]any, name string) map[string]string {
	out := map[string]string{}
	for _, r := range list(s["syscalls"]) {
		for _, n := range list(obj(r)["names"]) {
			if n == name {
				k := "any"
				if a := list(obj(r)["args"]); len(a) > 0 {
					k = fmt.Sprint(obj(a[0])["value"])
				}
				out[k] = fmt.Sprint(obj(r)["action"])
			}
		}
	}
	return out
}

func TestSocketCallsAreAskedAbout(t *testing.T) {
	// Like Docker's own filter: every family but 40 (vsock).
	s := filterOf(t, `{"defaultAction":"SCMP_ACT_ERRNO","syscalls":[{"names":["read","accept","accept4"],"action":"SCMP_ACT_ALLOW"},
		{"names":["socket"],"action":"SCMP_ACT_ALLOW","args":[{"index":0,"value":40,"op":"SCMP_CMP_NE"}]}]}`)
	a := actionsFor(s, "socket")
	if a["2"] != "SCMP_ACT_NOTIFY" || a["10"] != "SCMP_ACT_NOTIFY" || a["1"] != "SCMP_ACT_ALLOW" || a["40"] != "" || a["any"] != "" {
		t.Errorf("socket: %v", a)
	}
	if actionsFor(s, "accept4")["any"] != "SCMP_ACT_NOTIFY" || actionsFor(s, "read")["any"] != "SCMP_ACT_ALLOW" || s["listenerPath"] != usersSock {
		t.Errorf("%v", s)
	}
	// What was refused stays refused.
	s = filterOf(t, `{"defaultAction":"SCMP_ACT_ERRNO","syscalls":[{"names":["read"],"action":"SCMP_ACT_ALLOW"}]}`)
	if len(actionsFor(s, "socket")) != 0 || len(actionsFor(s, "accept")) != 0 {
		t.Errorf("a refused call was opened: %v", s)
	}
	s = filterOf(t, `{"defaultAction":"SCMP_ACT_ALLOW"}`)
	if len(actionsFor(s, "socket")) != 2 {
		t.Errorf("privileged: %v", s)
	}
}

func TestCallerIsRead(t *testing.T) {
	u, p, err := parseStatus("Name:\tx\nTgid:\t42\nPid:\t43\nUid:\t0\t0\t0\t65532\n")
	if u != 65532 || p != 42 || err != nil {
		t.Error(u, p, err)
	}
	if _, _, err := parseStatus("Name:\tx\n"); err == nil {
		t.Error("an unreadable status was accepted")
	}
}

func TestPeerAddress(t *testing.T) {
	b := peerBytes(&unix.SockaddrInet4{Port: 0x1234, Addr: [4]byte{1, 2, 3, 4}})
	if len(b) != 16 || b[0] != 2 || b[2] != 0x12 || b[3] != 0x34 || b[7] != 4 {
		t.Error(b)
	}
	if b := peerBytes(&unix.SockaddrInet6{}); len(b) != 28 || b[0] != 10 {
		t.Error(b)
	}
}

func TestS6ImagesAreToldTheyAreProcess1(t *testing.T) {
	root := t.TempDir()
	if wantsProcess1(root) {
		t.Error("an empty image was taken for s6")
	}
	os.MkdirAll(root+"/package/admin/s6-overlay-3.2.1.0", 0o755)
	if !wantsProcess1(root) {
		t.Error("s6-overlay was not recognised")
	}
	var s map[string]any
	json.Unmarshal([]byte(`{"defaultAction":"SCMP_ACT_ERRNO","syscalls":[{"names":["read","getpid"],"action":"SCMP_ACT_ALLOW"},{"names":["getpid"],"action":"SCMP_ACT_ALLOW"}]}`), &s)
	sayProcess1(s)
	if len(list(s["syscalls"])) != 2 || actionsFor(s, "getpid")["any"] != "SCMP_ACT_NOTIFY" || actionsFor(s, "read")["any"] != "SCMP_ACT_ALLOW" {
		t.Error(s)
	}
	if p := mainProcess([]byte(`{"ociVersion":"1.2.0","pid":9,"state":{"id":"x","pid":7}}`)); p != 7 {
		t.Error(p)
	}
}

func TestSignalsStayInTheContainer(t *testing.T) {
	for _, c := range []struct {
		filter string
		asked  bool
	}{
		{`{"defaultAction":"SCMP_ACT_ERRNO","syscalls":[{"names":["read","kill","tkill"],"action":"SCMP_ACT_ALLOW"}]}`, true},
		{`{"defaultAction":"SCMP_ACT_ERRNO","syscalls":[{"names":["read"],"action":"SCMP_ACT_ALLOW"}]}`, false},
		{`null`, true},
	} {
		var s map[string]any
		json.Unmarshal([]byte(c.filter), &s)
		s = guardSeccomp(s)
		askAboutSignals(s)
		a := actionsFor(s, "kill")
		if want := map[bool]int{true: 1, false: 0}[c.asked]; len(a) != want || c.asked && a["any"] != "SCMP_ACT_NOTIFY" {
			t.Errorf("%s: %v", c.filter, a)
		}
	}
	h := &userHelper{group: "/docker/abc"}
	if h.judgeSignal(0) != nil || h.judgeSignal(-1) != unix.EPERM || h.judgeSignal(1) != unix.ESRCH || h.judgeSignal(-1<<30) != unix.ESRCH {
		t.Error("wrong judgement")
	}
	if !inGroup("/docker/abc", "/docker/abc") || !inGroup("/docker/abc/x", "/docker/abc") || inGroup("/docker/abcd", "/docker/abc") || inGroup("/x", "/") || inGroup("", "") {
		t.Error("wrong control group")
	}
}
