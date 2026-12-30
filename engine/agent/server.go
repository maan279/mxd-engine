package main

import (
	"context"
	"encoding/binary"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"slices"
	"sort"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"time"

	"github.com/creack/pty"
)

// homeDir is where commands and terminals start. Tests point it at a folder they may enter.
var homeDir = "/root"

type server struct {
	cfg    Config
	docker *http.Client
}

func dockerClient(sock string) *http.Client {
	return &http.Client{Timeout: 20 * time.Second, Transport: &http.Transport{
		DialContext: func(ctx context.Context, _, _ string) (net.Conn, error) {
			var d net.Dialer
			return d.DialContext(ctx, "unix", sock)
		}}}
}

func writeJSON(w http.ResponseWriter, v any) {
	w.Header().Set("Content-Type", "application/json")
	json.NewEncoder(w).Encode(v)
}

func fail(w http.ResponseWriter, code int, err error) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(code)
	json.NewEncoder(w).Encode(map[string]string{"message": err.Error()})
}

func (s *server) getDocker(path string, v any) error {
	r, err := s.docker.Get("http://docker" + path)
	if err != nil {
		return err
	}
	defer r.Body.Close()
	if r.StatusCode != 200 {
		return fmt.Errorf("docker answered %s", r.Status)
	}
	return json.NewDecoder(r.Body).Decode(v)
}

func (s *server) status(w http.ResponseWriter, _ *http.Request) {
	out := map[string]any{"ready": false}
	var v struct{ Version, KernelVersion, Arch string }
	if err := s.getDocker("/version", &v); err == nil {
		out["ready"], out["docker"], out["kernel"], out["arch"] = true, v.Version, v.KernelVersion, v.Arch
	}
	out["compose"] = composeVersion()
	var fs syscall.Statfs_t
	if syscall.Statfs("/data", &fs) == nil {
		out["diskTotal"] = fs.Blocks * uint64(fs.Bsize)
		out["diskFree"] = fs.Bavail * uint64(fs.Bsize)
	}
	mem := meminfo()
	out["memTotal"], out["memAvailable"] = mem["MemTotal"], mem["MemAvailable"]
	if b, err := os.ReadFile("/proc/uptime"); err == nil {
		f, _ := strconv.ParseFloat(strings.Fields(string(b))[0], 64)
		out["uptime"] = int(f)
	}
	writeJSON(w, out)
}

// Starting the Compose plugin is slow under emulation, so ask it once.
var composeVersion = sync.OnceValue(func() string {
	b, _ := exec.Command("docker", "compose", "version", "--short").Output()
	return strings.TrimSpace(string(b))
})

func meminfo() map[string]uint64 {
	m := map[string]uint64{}
	b, _ := os.ReadFile("/proc/meminfo")
	for _, l := range strings.Split(string(b), "\n") {
		f := strings.Fields(l)
		if len(f) >= 2 {
			n, _ := strconv.ParseUint(f[1], 10, 64)
			m[strings.TrimSuffix(f[0], ":")] = n * 1024
		}
	}
	return m
}

type Port struct {
	Port  int    `json:"port"`
	Proto string `json:"proto"`
	Name  string `json:"name"`
	Open  bool   `json:"open"` // whether the phone side could open it
}

// ports lists what the phone side must carry into the engine.
func (s *server) ports(w http.ResponseWriter, _ *http.Request) {
	var cs []struct {
		Names []string
		Ports []struct {
			PublicPort int
			Type       string
			IP         string
		}
		HostConfig struct{ NetworkMode string }
	}
	if err := s.getDocker("/containers/json", &cs); err != nil {
		fail(w, 502, err)
		return
	}
	seen := map[string]Port{}
	hostNet := ""
	for _, c := range cs {
		name := ""
		if len(c.Names) > 0 {
			name = strings.TrimPrefix(c.Names[0], "/")
		}
		if c.HostConfig.NetworkMode == "host" {
			hostNet = name
		}
		for _, p := range c.Ports {
			if p.PublicPort > 0 && (p.Type == "tcp" || p.Type == "udp") && !strings.HasPrefix(p.IP, "127.") {
				seen[p.Type+strconv.Itoa(p.PublicPort)] = Port{Port: p.PublicPort, Proto: p.Type, Name: name}
			}
		}
	}
	// Containers on the host network don't declare ports, so look at what is listening.
	if hostNet != "" {
		_, own, _ := net.SplitHostPort(s.cfg.Listen)
		for _, p := range listeningTCP() {
			key := "tcp" + strconv.Itoa(p)
			if _, ok := seen[key]; !ok && strconv.Itoa(p) != own {
				seen[key] = Port{Port: p, Proto: "tcp", Name: hostNet}
			}
		}
	}
	list := make([]Port, 0, len(seen))
	open := openPorts()
	for _, p := range seen {
		p.Open = slices.Contains(open, p.key())
		list = append(list, p)
	}
	sort.Slice(list, func(i, j int) bool { return list[i].Port < list[j].Port })
	writeJSON(w, list)
}

func (p Port) key() string { return fmt.Sprintf("%s/%d", p.Proto, p.Port) }

// The forwarder writes down which ports it holds.
const openPortsPath = "/data/.native/ports.json"

func openPorts() (keys []string) {
	b, _ := os.ReadFile(openPortsPath)
	json.Unmarshal(b, &keys)
	return
}

func listeningTCP() []int {
	var out []int
	for _, f := range []string{"/proc/net/tcp", "/proc/net/tcp6"} {
		b, _ := os.ReadFile(f)
		out = append(out, parseListeners(string(b))...)
	}
	return out
}

func parseListeners(s string) []int {
	var out []int
	for i, l := range strings.Split(s, "\n") {
		f := strings.Fields(l)
		if i == 0 || len(f) < 4 || f[3] != "0A" {
			continue
		}
		addr, port, ok := strings.Cut(f[1], ":")
		if !ok || addr == "0100007F" || addr == "00000000000000000000000001000000" {
			continue
		}
		if n, err := strconv.ParseInt(port, 16, 32); err == nil {
			out = append(out, int(n))
		}
	}
	return out
}

type flushWriter struct {
	w  io.Writer
	rc *http.ResponseController
	mu sync.Mutex
}

func (f *flushWriter) Write(p []byte) (int, error) {
	f.mu.Lock()
	defer f.mu.Unlock()
	n, err := f.w.Write(p)
	f.rc.Flush()
	return n, err
}

// run executes a command in the engine and streams its output as plain text.
// The last line is "\x00exit <code>" so the app knows how it ended.
func (s *server) run(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Argv    []string `json:"argv"`
		Project string   `json:"project"`
		Env     []string `json:"env"`
	}
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil || len(req.Argv) == 0 {
		fail(w, 400, errors.New("argv is required"))
		return
	}
	dir := homeDir
	if req.Project != "" {
		d, err := s.projectDir(req.Project)
		if err != nil {
			fail(w, 400, err)
			return
		}
		dir = d
	}
	w.Header().Set("Content-Type", "text/plain; charset=utf-8")
	out := &flushWriter{w: w, rc: http.NewResponseController(w)}
	code := runWithFixes(func(env []string, o io.Writer) int {
		c := exec.CommandContext(r.Context(), req.Argv[0], req.Argv[1:]...)
		c.Dir = dir
		c.Env = append(append(os.Environ(), req.Env...), env...)
		c.Stdout, c.Stderr = o, o
		c.WaitDelay = 5 * time.Second
		err := c.Run()
		if errors.Is(err, exec.ErrNotFound) {
			fmt.Fprintln(o, err)
		}
		return exitCode(err)
	}, installCommand, out)
	fmt.Fprintf(out, "\x00exit %d\n", code)
}

// pty upgrades the connection to a raw terminal stream.
// Client frames: 1 byte type (0 data, 1 resize) + uint16 length + payload. Server sends raw bytes.
func (s *server) pty(w http.ResponseWriter, r *http.Request) {
	argv := r.URL.Query()["arg"]
	if len(argv) == 0 {
		argv = []string{"zsh", "-l"}
		if _, err := exec.LookPath("zsh"); err != nil {
			argv = []string{"bash", "-l"}
		}
	}
	c := exec.Command(argv[0], argv[1:]...)
	c.Dir = homeDir
	if p := r.URL.Query().Get("project"); p != "" {
		d, err := s.projectDir(p)
		if err != nil {
			fail(w, 400, err)
			return
		}
		c.Dir = d
	}
	c.Env = append(os.Environ(), "TERM=xterm-256color", "COLORTERM=truecolor", "HOME=/root", "LANG=C.UTF-8")
	f, err := pty.Start(c)
	if err != nil {
		fail(w, 500, err)
		return
	}
	defer func() { f.Close(); c.Process.Signal(syscall.SIGHUP); c.Wait() }()
	conn, buf, err := http.NewResponseController(w).Hijack()
	if err != nil {
		fail(w, 500, err)
		return
	}
	defer conn.Close()
	io.WriteString(conn, "HTTP/1.1 101 Switching Protocols\r\nConnection: Upgrade\r\nUpgrade: mxd-pty\r\n\r\n")
	go func() {
		io.Copy(conn, f)
		conn.Close()
	}()
	readFrames(buf, func(kind byte, p []byte) error {
		if kind == 1 && len(p) == 4 {
			return pty.Setsize(f, &pty.Winsize{Cols: binary.BigEndian.Uint16(p), Rows: binary.BigEndian.Uint16(p[2:])})
		}
		if kind == 0 {
			_, err := f.Write(p)
			return err
		}
		return nil
	})
}

func readFrames(r io.Reader, on func(byte, []byte) error) error {
	head := make([]byte, 3)
	for {
		if _, err := io.ReadFull(r, head); err != nil {
			return err
		}
		p := make([]byte, binary.BigEndian.Uint16(head[1:]))
		if _, err := io.ReadFull(r, p); err != nil {
			return err
		}
		if err := on(head[0], p); err != nil {
			return err
		}
	}
}

var projectName = regexp.MustCompile(`^[a-z0-9][a-z0-9_-]{0,62}$`)

func (s *server) projectDir(name string) (string, error) {
	if !projectName.MatchString(name) {
		return "", errors.New("project names use lowercase letters, digits, - and _")
	}
	return filepath.Join(s.cfg.Projects, name), nil
}

func (s *server) projectFile(r *http.Request) (string, error) {
	dir, err := s.projectDir(r.PathValue("name"))
	if err != nil {
		return "", err
	}
	p := r.URL.Query().Get("path")
	if p == "" {
		p = "compose.yaml"
	}
	if !filepath.IsLocal(p) {
		return "", errors.New("path must stay inside the project")
	}
	return filepath.Join(dir, p), nil
}

func (s *server) listProjects(w http.ResponseWriter, _ *http.Request) {
	es, _ := os.ReadDir(s.cfg.Projects)
	names := []string{}
	for _, e := range es {
		if e.IsDir() && projectName.MatchString(e.Name()) {
			names = append(names, e.Name())
		}
	}
	writeJSON(w, names)
}

func (s *server) readFile(w http.ResponseWriter, r *http.Request) {
	p, err := s.projectFile(r)
	if err != nil {
		fail(w, 400, err)
		return
	}
	b, err := os.ReadFile(p)
	if err != nil {
		fail(w, 404, err)
		return
	}
	w.Write(b)
}

func (s *server) writeFile(w http.ResponseWriter, r *http.Request) {
	p, err := s.projectFile(r)
	if err != nil {
		fail(w, 400, err)
		return
	}
	b, err := io.ReadAll(http.MaxBytesReader(w, r.Body, 64<<20))
	if err == nil {
		err = os.MkdirAll(filepath.Dir(p), 0o755)
	}
	if err == nil {
		err = os.WriteFile(p+".tmp", b, 0o644)
	}
	if err == nil {
		err = os.Rename(p+".tmp", p)
	}
	if err != nil {
		fail(w, 500, err)
		return
	}
	w.WriteHeader(204)
}

func (s *server) deleteProject(w http.ResponseWriter, r *http.Request) {
	d, err := s.projectDir(r.PathValue("name"))
	if err == nil {
		err = os.RemoveAll(d)
	}
	if err != nil {
		fail(w, 400, err)
		return
	}
	w.WriteHeader(204)
}
