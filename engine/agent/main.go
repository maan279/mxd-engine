// mxd-agent is the only process that the Android app talks to.
//
// Everything outside /_engine/ is proxied to the Docker API, so any Docker client
// works against it as long as it sends the bearer token.
package main

import (
	"context"
	"crypto/subtle"
	"encoding/json"
	"log"
	"net"
	"net/http"
	"net/http/httputil"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"time"
)

const (
	configPath = "/run/mxd/config.json"
	dockerSock = "/run/docker.sock"
)

// Config is written by the app to a small raw disk on every start.
type Config struct {
	Token    string            `json:"token"`
	Listen   string            `json:"listen"`
	Env      map[string]string `json:"env"`
	Projects string            `json:"projects"`
	DNS      []string          `json:"dns,omitempty"`
	CA       string            `json:"ca,omitempty"`

	// Native mode only.
	Forward       string      `json:"forward,omitempty"`       // where the phone side offers the API
	Share         bool        `json:"share,omitempty"`         // open published ports to the network
	Phone         PhoneFolder `json:"phone"`                   // the phone folder containers may use: see share.go
	FixUsers      bool        `json:"fixUsers,omitempty"`      // work around Android's traffic filter: see users.go
	StopWithStdin bool        `json:"stopWithStdin,omitempty"` // follow the app: see holder.go
}

func loadConfig(path string) (Config, error) {
	c := Config{Listen: ":2375", Projects: "/data/projects", Forward: "127.0.0.1:23750"}
	b, err := os.ReadFile(path)
	if err != nil {
		return c, err
	}
	return c, json.Unmarshal(b, &c)
}

func requireToken(token string, next http.Handler) http.Handler {
	want := []byte("Bearer " + token)
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		got := []byte(r.Header.Get("Authorization"))
		if token == "" || subtle.ConstantTimeCompare(got, want) != 1 {
			http.Error(w, `{"message":"missing or wrong engine token"}`, http.StatusUnauthorized)
			return
		}
		// Never forward the token to anything downstream.
		r.Header.Del("Authorization")
		next.ServeHTTP(w, r)
	})
}

func dockerProxy(sock string) http.Handler {
	target, _ := url.Parse("http://docker")
	p := httputil.NewSingleHostReverseProxy(target)
	p.FlushInterval = -1
	p.Transport = &http.Transport{
		DialContext: func(ctx context.Context, _, _ string) (net.Conn, error) {
			var d net.Dialer
			return d.DialContext(ctx, "unix", sock)
		},
		DisableCompression: true,
	}
	p.ErrorHandler = func(w http.ResponseWriter, _ *http.Request, err error) {
		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(http.StatusBadGateway)
		json.NewEncoder(w).Encode(map[string]string{"message": "Docker is not ready yet: " + err.Error()})
	}
	return p
}

func newHandler(c Config, sock string) http.Handler {
	s := &server{cfg: c, docker: dockerClient(sock)}
	mux := http.NewServeMux()
	mux.HandleFunc("GET /_engine/status", s.status)
	mux.HandleFunc("GET /_engine/ports", s.ports)
	mux.HandleFunc("GET /_engine/stats", s.stats)
	mux.HandleFunc("GET /_engine/volumes", s.volumes)
	mux.HandleFunc("GET /_engine/volumes/{name}/backup", s.backupVolume)
	mux.HandleFunc("POST /_engine/volumes/{name}/restore", s.restoreVolume)
	mux.HandleFunc("POST /_engine/run", s.run)
	mux.HandleFunc("GET /_engine/pty", s.pty)
	mux.HandleFunc("GET /_engine/projects", s.listProjects)
	mux.HandleFunc("GET /_engine/projects/{name}/files", s.listFiles)
	mux.HandleFunc("GET /_engine/projects/{name}/file", s.readFile)
	mux.HandleFunc("PUT /_engine/projects/{name}/file", s.writeFile)
	mux.HandleFunc("DELETE /_engine/projects/{name}", s.deleteProject)
	mux.Handle("/", dockerProxy(sock))
	return requireToken(c.Token, mux)
}

func main() {
	if filepath.Base(os.Args[0]) == "runc" {
		runcMain(os.Args[1:])
	}
	if len(os.Args) > 1 {
		switch os.Args[1] {
		case "fix-run":
			os.Exit(fixRunMain(os.Args[2:]))
		case "dockerd":
			dockerdMain(os.Args[2:])
		case "native":
			os.Exit(nativeMain(os.Args[2:]))
		case "users":
			log.Fatal(usersMain())
		case "socket":
			log.Fatal(serveFiltered(os.Args[2], "/run/mxd/engine.sock"))
		}
	}
	c, err := loadConfig(configPath)
	if err != nil {
		log.Fatalf("config: %v", err)
	}
	for k, v := range c.Env {
		os.Setenv(k, v)
	}
	os.MkdirAll(c.Projects, 0o755)
	srv := &http.Server{Addr: c.Listen, Handler: newHandler(c, dockerSock), ReadHeaderTimeout: 20 * time.Second}
	log.Printf("agent listening on %s", strings.TrimSpace(c.Listen))
	log.Fatal(srv.ListenAndServe())
}
