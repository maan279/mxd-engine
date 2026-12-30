package main

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"maps"
	"net"
	"net/http"
	"os"
	"runtime"
	"slices"
	"strings"
	"sync"
	"syscall"
	"time"

	"golang.org/x/sys/unix"
)

// The engine has its own network, separate from the phone's. The forwarder sits on the phone's
// side and carries connections in, so nothing in the phone's firewall or routing changes.

// netDialer holds on to the file itself: a bare number would stop being valid when Go cleans up.
type netDialer struct{ ns *os.File }

// dial opens a connection from inside the engine's network.
func (d netDialer) dial(network, addr string) (net.Conn, error) {
	type result struct {
		c   net.Conn
		err error
	}
	ch := make(chan result)
	go func() {
		// The thread changes network, so it is never given back to Go: exiting without
		// unlocking ends it.
		runtime.LockOSThread()
		if err := unix.Setns(int(d.ns.Fd()), unix.CLONE_NEWNET); err != nil {
			ch <- result{nil, err}
			return
		}
		c, err := (&net.Dialer{Timeout: 5 * time.Second}).Dial(network, addr)
		ch <- result{c, err}
	}()
	r := <-ch
	return r.c, r.err
}

type forwarder struct {
	dialer netDialer
	bind   string
	open   map[string]io.Closer
	failed map[string]bool
}

func serveTCP(l net.Listener, dial func() (net.Conn, error)) {
	for {
		c, err := l.Accept()
		if err != nil {
			return
		}
		go func() {
			defer c.Close()
			up, err := dial()
			if err != nil {
				if !errors.Is(err, syscall.ECONNREFUSED) {
					log.Printf("cannot reach the engine for %s: %v", l.Addr(), err)
				}
				return
			}
			defer up.Close()
			var wg sync.WaitGroup
			copyHalf := func(dst, src net.Conn) {
				defer wg.Done()
				io.Copy(dst, src)
				if t, ok := dst.(*net.TCPConn); ok {
					t.CloseWrite()
				}
			}
			wg.Add(2)
			go copyHalf(up, c)
			go copyHalf(c, up)
			wg.Wait()
		}()
	}
}

func serveUDP(l net.PacketConn, dial func() (net.Conn, error)) {
	var mu sync.Mutex
	peers := map[string]net.Conn{}
	buf := make([]byte, 65535)
	for {
		n, from, err := l.ReadFrom(buf)
		if err != nil {
			return
		}
		mu.Lock()
		up := peers[from.String()]
		mu.Unlock()
		if up == nil {
			if up, err = dial(); err != nil {
				continue
			}
			mu.Lock()
			peers[from.String()] = up
			mu.Unlock()
			go func() {
				b := make([]byte, 65535)
				for {
					up.SetReadDeadline(time.Now().Add(90 * time.Second))
					n, err := up.Read(b)
					if err != nil {
						break
					}
					l.WriteTo(b[:n], from)
				}
				up.Close()
				mu.Lock()
				delete(peers, from.String())
				mu.Unlock()
			}()
		}
		up.Write(buf[:n])
	}
}

func (f *forwarder) listen(p Port) (io.Closer, error) {
	addr := fmt.Sprintf("%s:%d", f.bind, p.Port)
	dial := func() (net.Conn, error) { return f.dialer.dial(p.Proto, fmt.Sprintf("127.0.0.1:%d", p.Port)) }
	if p.Proto == "udp" {
		l, err := net.ListenPacket("udp4", addr)
		if err == nil {
			go serveUDP(l, dial)
		}
		return l, err
	}
	l, err := net.Listen("tcp4", addr)
	if err == nil {
		go serveTCP(l, dial)
	}
	return l, err
}

func (f *forwarder) apply(want []Port) {
	keep := map[string]bool{}
	for _, p := range want {
		key := p.key()
		keep[key] = true
		if f.open[key] != nil {
			continue
		}
		c, err := f.listen(p)
		if err != nil {
			if !f.failed[key] {
				log.Printf("port %s for %s: %v", key, p.Name, err)
			}
			f.failed[key] = true
			continue
		}
		delete(f.failed, key)
		f.open[key] = c
	}
	for key, c := range f.open {
		if !keep[key] {
			c.Close()
			delete(f.open, key)
		}
	}
}

// share chooses who can reach the ports. Changing it opens them all again.
func (f *forwarder) share(on bool) {
	bind := "127.0.0.1"
	if on {
		bind = "0.0.0.0"
	}
	if bind != f.bind {
		f.bind = bind
		f.apply(nil)
	}
}

// runForwarder serves the engine's API on the phone and follows the published ports.
// It also passes on settings that can change while the engine runs.
func runForwarder(pid int, c Config, configFile, portsFile, dnsFile string) error {
	ns, err := os.Open(fmt.Sprintf("/proc/%d/ns/net", pid))
	if err != nil {
		return err
	}
	f := &forwarder{dialer: netDialer{ns}, open: map[string]io.Closer{}, failed: map[string]bool{}}
	api, err := net.Listen("tcp4", c.Forward)
	if err != nil {
		return fmt.Errorf("another app uses %s, which the engine needs (%w)", c.Forward, err)
	}
	dialAPI := func() (net.Conn, error) { return f.dialer.dial("tcp", "127.0.0.1:2375") }
	go serveTCP(api, dialAPI)
	client := &http.Client{Timeout: 20 * time.Second, Transport: &http.Transport{
		DialContext: func(context.Context, string, string) (net.Conn, error) { return dialAPI() }}}
	last, dns := "", ""
	for ; ; time.Sleep(2 * time.Second) {
		if now, err := loadConfig(configFile); err == nil {
			c.Share, c.DNS = now.Share, now.DNS
		}
		f.share(c.Share)
		if d := resolvConf(c.DNS); d != dns {
			dns = d
			os.WriteFile(dnsFile, []byte(d), 0o644)
		}
		req, _ := http.NewRequest("GET", "http://engine/_engine/ports", nil)
		req.Header.Set("Authorization", "Bearer "+c.Token)
		r, err := client.Do(req)
		if err != nil {
			continue // still starting
		}
		var ports []Port
		if r.StatusCode == 200 && json.NewDecoder(r.Body).Decode(&ports) == nil {
			f.apply(ports)
			b, _ := json.Marshal(slices.Sorted(maps.Keys(f.open)))
			if string(b) != last {
				last = string(b)
				os.WriteFile(portsFile, b, 0o600)
			}
		}
		r.Body.Close()
	}
}

func resolvConf(servers []string) string {
	if len(servers) == 0 {
		servers = []string{"1.1.1.1"}
	}
	return "nameserver " + strings.Join(servers, "\nnameserver ") + "\n"
}
