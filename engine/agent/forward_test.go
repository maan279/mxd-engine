package main

import (
	"io"
	"net"
	"os"
	"runtime"
	"testing"
	"time"
)

// Needs root, because entering a network does. A dialer must keep working after Go has cleaned up.
func TestDialerSurvivesCleanup(t *testing.T) {
	if os.Geteuid() != 0 {
		t.Skip("needs root")
	}
	l, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer l.Close()
	go serveTCP(l, func() (net.Conn, error) {
		a, b := net.Pipe()
		go func() { b.Write([]byte("hi")); b.Close() }()
		return a, nil
	})
	open := func() netDialer {
		ns, err := os.Open("/proc/self/ns/net")
		if err != nil {
			t.Fatal(err)
		}
		return netDialer{ns}
	}
	d := open()
	for range 3 {
		runtime.GC()
		time.Sleep(20 * time.Millisecond)
		c, err := d.dial("tcp", l.Addr().String())
		if err != nil {
			t.Fatal(err)
		}
		if b, _ := io.ReadAll(c); string(b) != "hi" {
			t.Errorf("got %q", b)
		}
	}
}
