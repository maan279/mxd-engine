package main

import (
	"bytes"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"slices"
	"strconv"
	"strings"
	"testing"
)

func testServer(t *testing.T) *httptest.Server { return testServerIn(t, t.TempDir()) }

func testServerIn(t *testing.T, projects string) *httptest.Server {
	sock := filepath.Join(t.TempDir(), "d.sock")
	l, err := net.Listen("unix", sock)
	if err != nil {
		t.Fatal(err)
	}
	go http.Serve(l, http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Header.Get("Authorization") != "" {
			t.Error("token leaked to docker")
		}
		if r.URL.Path == "/containers/json" {
			io.WriteString(w, `[{"Names":["/web"],"Ports":[{"IP":"0.0.0.0","PublicPort":8080,"Type":"tcp"},{"IP":"::","PublicPort":8080,"Type":"tcp"},{"IP":"127.0.0.1","PublicPort":9,"Type":"tcp"},{"Type":"tcp"}]}]`)
			return
		}
		io.WriteString(w, "docker:"+r.URL.Path)
	}))
	s := httptest.NewServer(newHandler(Config{Token: "t", Listen: ":2375", Projects: projects}, sock))
	t.Cleanup(s.Close)
	return s
}

func do(t *testing.T, s *httptest.Server, method, path, body, token string) (int, string) {
	r, _ := http.NewRequest(method, s.URL+path, strings.NewReader(body))
	if token != "" {
		r.Header.Set("Authorization", "Bearer "+token)
	}
	res, err := http.DefaultClient.Do(r)
	if err != nil {
		t.Fatal(err)
	}
	defer res.Body.Close()
	b, _ := io.ReadAll(res.Body)
	return res.StatusCode, string(b)
}

func TestAuthAndProxy(t *testing.T) {
	s := testServer(t)
	for _, tok := range []string{"", "wrong"} {
		if c, _ := do(t, s, "GET", "/_ping", "", tok); c != 401 {
			t.Fatalf("token %q got %d", tok, c)
		}
	}
	if c, b := do(t, s, "GET", "/v1.47/info", "", "t"); c != 200 || b != "docker:/v1.47/info" {
		t.Fatal(c, b)
	}
}

func TestEmptyTokenNeverAllows(t *testing.T) {
	h := requireToken("", http.NotFoundHandler())
	r := httptest.NewRequest("GET", "/", nil)
	r.Header.Set("Authorization", "Bearer ")
	w := httptest.NewRecorder()
	h.ServeHTTP(w, r)
	if w.Code != 401 {
		t.Fatal(w.Code)
	}
}

func TestPorts(t *testing.T) {
	if _, b := do(t, testServer(t), "GET", "/_engine/ports", "", "t"); strings.TrimSpace(b) != `[{"port":8080,"proto":"tcp","name":"web","open":false}]` {
		t.Fatal(b)
	}
}

func TestProjects(t *testing.T) {
	s := testServer(t)
	if c, b := do(t, s, "PUT", "/_engine/projects/web/file?path=conf/a.txt", "hi", "t"); c != 204 {
		t.Fatal(c, b)
	}
	if _, b := do(t, s, "GET", "/_engine/projects/web/file?path=conf/a.txt", "", "t"); b != "hi" {
		t.Fatal(b)
	}
	if c, _ := do(t, s, "PUT", "/_engine/projects/web/file?path=../../x", "hi", "t"); c != 400 {
		t.Fatal("escape allowed", c)
	}
	if c, _ := do(t, s, "DELETE", "/_engine/projects/..%2f", "", "t"); c != 400 {
		t.Fatal("bad name allowed", c)
	}
	if _, b := do(t, s, "GET", "/_engine/projects", "", "t"); strings.TrimSpace(b) != `["web"]` {
		t.Fatal(b)
	}
}

func TestProjectFiles(t *testing.T) {
	projects := t.TempDir()
	s := testServerIn(t, projects)
	const at = "/_engine/projects/web/"
	put := func(p, text string) {
		t.Helper()
		if c, b := do(t, s, "PUT", at+"file?path="+p, text, "t"); c != 204 {
			t.Fatal(p, c, b)
		}
	}
	put("compose.yaml", "services: {}")
	put("a/b/conf.txt", "x")
	put(".git/config", "x")
	put(".install.log", "x")
	dir := filepath.Join(projects, "web")
	outside := filepath.Join(t.TempDir(), "secret")
	os.WriteFile(outside, []byte("secret"), 0o600)
	os.Symlink(outside, filepath.Join(dir, "link"))
	os.Symlink(filepath.Dir(outside), filepath.Join(dir, "folder"))
	if _, b := do(t, s, "GET", at+"files", "", "t"); strings.TrimSpace(b) != `{"files":[{"path":"compose.yaml","size":12},{"path":"a/b/conf.txt","size":1}],"more":false}` {
		t.Fatal(b)
	}
	for _, p := range []string{"link", "folder/secret"} {
		if c, b := do(t, s, "GET", at+"file?path="+p, "", "t"); c != 400 || strings.Contains(b, `"secret"`) {
			t.Fatal("followed a link out", c, b)
		}
		if c, _ := do(t, s, "PUT", at+"file?path="+p, "bad", "t"); c != 400 {
			t.Fatal("wrote through a link", c)
		}
	}
	if b, _ := os.ReadFile(outside); string(b) != "secret" {
		t.Fatal("changed a file outside")
	}

	// The same file stays, with its rights, also when the new text is shorter.
	f := filepath.Join(dir, "a/b/conf.txt")
	put("a/b/conf.txt", "a long text")
	os.Chmod(f, 0o600)
	before, _ := os.Stat(f)
	put("a/b/conf.txt", "short")
	after, _ := os.Stat(f)
	if b, _ := os.ReadFile(f); string(b) != "short" || !os.SameFile(before, after) || after.Mode().Perm() != 0o600 {
		t.Fatal(string(b), after.Mode())
	}

	os.WriteFile(filepath.Join(dir, "x.png"), []byte{0x89, 'P', 0, 1}, 0o644)
	os.WriteFile(filepath.Join(dir, "big"), make([]byte, maxText+1), 0o644)
	for p, want := range map[string]int{"x.png": 415, "big": 413, "a": 400, "none": 404} {
		if c, b := do(t, s, "GET", at+"file?path="+p, "", "t"); c != want {
			t.Fatal(p, c, b)
		}
	}
	if c, _ := do(t, s, "PUT", at+"file?path=a", "x", "t"); c != 400 {
		t.Fatal("wrote over a folder", c)
	}
}

func TestManyProjectFiles(t *testing.T) {
	projects := t.TempDir()
	s := testServerIn(t, projects)
	dir := filepath.Join(projects, "web")
	os.MkdirAll(filepath.Join(dir, "a"), 0o755)
	for i := range maxFiles + 5 {
		os.WriteFile(filepath.Join(dir, "a", strconv.Itoa(i)), nil, 0o644)
	}
	os.WriteFile(filepath.Join(dir, "z.yaml"), nil, 0o644)
	_, b := do(t, s, "GET", "/_engine/projects/web/files", "", "t")
	if !strings.HasPrefix(b, `{"files":[{"path":"z.yaml"`) || !strings.Contains(b, `"more":true`) || strings.Count(b, `"path"`) != maxFiles {
		t.Fatal(b[:200])
	}
}

func TestRunReportsExit(t *testing.T) {
	old := homeDir
	homeDir = t.TempDir()
	t.Cleanup(func() { homeDir = old })
	_, b := do(t, testServer(t), "POST", "/_engine/run", `{"argv":["sh","-c","echo hi; exit 3"]}`, "t")
	if b != "hi\n\x00exit 3\n" {
		t.Fatalf("%q", b)
	}
}

func TestFixesArchOnce(t *testing.T) {
	var out bytes.Buffer
	n := 0
	code := runWithFixes(func(env []string, o io.Writer) int {
		n++
		if slices.Contains(env, "DOCKER_DEFAULT_PLATFORM=linux/amd64") {
			return 0
		}
		io.WriteString(o, "no matching manifest for linux/arm64/v8 in the manifest list entries")
		return 1
	}, nil, &out)
	if code != 0 || n != 2 {
		t.Fatal(code, n)
	}
	n = 0
	code = runWithFixes(func([]string, io.Writer) int { n++; io.WriteString(&out, ""); return 5 }, nil, &out)
	if code != 5 || n != 1 {
		t.Fatal("retried an unknown failure", code, n)
	}
}

func TestDiagnose(t *testing.T) {
	for in, pkg := range map[string]string{
		"bash: line 1: make: command not found":                                     "make",
		"sh: htop: not found":                                                       "htop",
		`exec: "terraform": executable file not found in $PATH`:                     "terraform",
		`OCI runtime exec failed: exec: "bash": executable file not found in $PATH`: "",
		"permission denied":                                                         "",
	} {
		f := diagnose(in)
		got := ""
		if f != nil {
			got = f.pkg
		}
		if got != pkg {
			t.Errorf("%q: got %q want %q", in, got, pkg)
		}
	}
}

func TestParseListeners(t *testing.T) {
	in := "head\n 0: 00000000:1F90 00000000:0000 0A x\n 1: 0100007F:0016 0:0 0A x\n 2: 00000000:0050 0:0 01 x\n"
	if got := parseListeners(in); !slices.Equal(got, []int{8080}) {
		t.Fatal(got)
	}
}
