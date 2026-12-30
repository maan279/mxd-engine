package main

import (
	"encoding/json"
	"fmt"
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
