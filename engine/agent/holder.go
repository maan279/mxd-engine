package main

import (
	"bufio"
	"context"
	"fmt"
	"io"
	"log"
	"net"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"strings"
	"sync"
	"time"
)

// The app holds a line to the engine for as long as it lives. When the user taps Stop, the app
// says so on that line. When the line just breaks, something killed the app: some phones do that
// when it is swiped away. The engine then keeps the containers running and brings the app's
// service back, so there is always a notification to stop it with. If the user stopped the app on
// purpose, or it doesn't come back, the engine stops.

const (
	comeBackLimit = 30 * time.Second
	// An app that keeps crashing must not be started for ever.
	maxComeBacks     = 5
	comeBacksCounted = 5 * time.Minute
)

type holders struct {
	mu     sync.Mutex
	count  int
	appPid string
	stop   chan struct{} // the user asked to stop
	lost   chan struct{} // nobody holds the engine any more
}

func newHolders() *holders {
	return &holders{stop: make(chan struct{}, 1), lost: make(chan struct{}, 1)}
}

func signalOnce(c chan struct{}) {
	select {
	case c <- struct{}{}:
	default:
	}
}

func (h *holders) held() bool { h.mu.Lock(); defer h.mu.Unlock(); return h.count > 0 }

// add counts a new line at once and follows it in the background.
// The app sends "app PID" first, and "stop" when the user wants the engine to end.
func (h *holders) add(r io.Reader, closed func()) {
	h.mu.Lock()
	h.count++
	h.mu.Unlock()
	go func() {
		s := bufio.NewScanner(r)
		for s.Scan() {
			word, rest, _ := strings.Cut(strings.TrimSpace(s.Text()), " ")
			switch word {
			case "app":
				h.mu.Lock()
				h.appPid = rest
				h.mu.Unlock()
			case "stop":
				signalOnce(h.stop)
			}
		}
		closed()
		h.mu.Lock()
		h.count--
		last := h.count == 0
		h.mu.Unlock()
		if last {
			signalOnce(h.lost)
		}
	}()
}

// follow returns when the engine should stop, and says why.
func (h *holders) follow(comeBack func(pid string) error) string {
	var before []time.Time
	for {
		select {
		case <-h.stop:
			return "the user stopped the engine"
		case <-h.lost:
		}
		select {
		case <-h.stop: // "stop" and the end of the line arrive together
			return "the user stopped the engine"
		default:
		}
		if h.held() {
			continue
		}
		now := time.Now()
		for len(before) > 0 && now.Sub(before[0]) > comeBacksCounted {
			before = before[1:]
		}
		if len(before) >= maxComeBacks {
			return "the app keeps going away"
		}
		before = append(before, now)
		h.mu.Lock()
		pid := h.appPid
		h.mu.Unlock()
		if err := comeBack(pid); err != nil {
			return err.Error()
		}
	}
}

// app is the Android app that owns the engine's folder.
type app struct{ user, name string }

var appDir = regexp.MustCompile(`^/data/(?:user/(\d+)|data)/([A-Za-z0-9_.]+)/files/engine/?$`)

func appOf(dir string) *app {
	m := appDir.FindStringSubmatch(filepath.Clean(dir))
	if m == nil {
		return nil
	}
	if m[1] == "" {
		m[1] = "0"
	}
	return &app{m[1], m[2]}
}

func android(name string, args ...string) (string, error) {
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	b, err := exec.CommandContext(ctx, "/system/bin/"+name, args...).CombinedOutput()
	return string(b), err
}

// bringBack starts the app's service again and waits until it holds the engine.
func (a *app) bringBack(h *holders, pid string) error {
	if a == nil {
		return fmt.Errorf("the app went away")
	}
	log.Print("the app was closed by the phone; keeping the containers running and starting its service again")
	time.Sleep(time.Second) // Android writes down why it ended the app
	for end := time.Now().Add(comeBackLimit); time.Now().Before(end); {
		if h.held() {
			break
		}
		pkg, err := android("dumpsys", "package", a.name)
		if err != nil {
			return fmt.Errorf("cannot ask Android about the app: %w", err)
		}
		exits, _ := android("dumpsys", "activity", "exit-info", a.name)
		if stoppedOnPurpose(pkg, exits, a.user, pid) {
			return fmt.Errorf("the app was stopped or removed in Android's settings")
		}
		if out, err := android("cmd", "activity", "start-foreground-service", "--user", a.user, "-n", a.name+"/dev.mxd.engine.core.EngineService"); err != nil {
			log.Printf("cannot start the app's service: %v %s", err, strings.TrimSpace(out))
		}
		for range 50 {
			if h.held() || !time.Now().Before(end) {
				break
			}
			time.Sleep(200 * time.Millisecond)
		}
	}
	if !h.held() {
		return fmt.Errorf("the app did not come back")
	}
	log.Print("the app is back")
	return nil
}

var exitPid = regexp.MustCompile(`\bpid=(\d+)\b`)

// stoppedOnPurpose reads Android's own records. A force-stop or removal shows in the package's
// state. The Stop button in the list of active apps only shows in the reason the process ended.
func stoppedOnPurpose(pkg, exits, user, pid string) bool {
	installed := false
	for _, l := range strings.Split(pkg, "\n") {
		if l = strings.TrimSpace(l); strings.HasPrefix(l, "User "+user+":") && strings.Contains(l, " installed=") {
			installed = strings.Contains(l, " installed=true")
			if strings.Contains(l, " stopped=true") {
				return true
			}
		}
	}
	if !installed {
		return true
	}
	current := ""
	for _, l := range strings.Split(exits, "\n") {
		if m := exitPid.FindStringSubmatch(l); m != nil {
			current = m[1]
		}
		if pid != "" && current == pid && (strings.Contains(l, "(FORCE STOP)") || strings.Contains(l, "(STOP APP)")) {
			return true
		}
	}
	return false
}

func controlSocket(dir string) string { return filepath.Join(dir, "control.sock") }

const attached = "attached"

// listenForApp lets a restarted app take hold of the running engine. Only root can open the socket.
func listenForApp(dir string, h *holders) (io.Closer, error) {
	path := controlSocket(dir)
	os.Remove(path)
	l, err := net.Listen("unix", path)
	if err != nil {
		return nil, err
	}
	if err := os.Chmod(path, 0o600); err != nil {
		l.Close()
		return nil, err
	}
	go func() {
		for {
			c, err := l.Accept()
			if err != nil {
				return
			}
			// Counted before the answer, so an app that hears it is really holding the engine.
			h.add(c, func() { c.Close() })
			io.WriteString(c, attached+"\n")
		}
	}()
	return l, nil
}

// attachNative is what a restarted app runs through su. It passes the app's line on, and ends when
// the engine does. Code 3 means that there is no engine to hold.
func attachNative(dir string, in io.Reader, out io.Writer) int {
	c, err := net.DialTimeout("unix", controlSocket(dir), 3*time.Second)
	if err != nil {
		return 3
	}
	defer c.Close()
	c.SetReadDeadline(time.Now().Add(5 * time.Second))
	r := bufio.NewReader(c)
	if line, err := r.ReadString('\n'); err != nil || strings.TrimSpace(line) != attached {
		return 3
	}
	c.SetReadDeadline(time.Time{})
	fmt.Fprintln(out, attached)
	ended := make(chan struct{})
	go func() { io.Copy(io.Discard, r); close(ended) }()
	gone := make(chan bool, 1)
	go func() {
		stopping := false
		for s := bufio.NewScanner(in); s.Scan(); {
			stopping = stopping || strings.TrimSpace(s.Text()) == "stop"
			if _, err := fmt.Fprintln(c, s.Text()); err != nil {
				break
			}
		}
		gone <- stopping
	}()
	select {
	case <-ended:
	case stopping := <-gone:
		if !stopping {
			return 0 // the app is gone, and closing the socket tells the engine
		}
		<-ended
	}
	// The engine's starter clears up after it.
	for range 50 {
		if _, err := os.Stat(phoneCgroup); err != nil {
			break
		}
		time.Sleep(100 * time.Millisecond)
	}
	return 0
}
