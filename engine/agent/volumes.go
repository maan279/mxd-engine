package main

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"slices"
	"strings"
)

// Volumes for the app: what is in use, and backups as ordinary .tar.gz files.

type volumeInfo struct {
	Name    string   `json:"name"`
	Size    int64    `json:"size"`
	Project string   `json:"project"`
	Named   bool     `json:"named"`
	UsedBy  []string `json:"usedBy"`
	Running bool     `json:"running"` // a container that uses it runs
}

type dockerContainer struct {
	ID     string `json:"Id"`
	Names  []string
	State  string
	Mounts []struct{ Type, Name string }
}

func (c dockerContainer) uses(volume string) bool {
	return slices.ContainsFunc(c.Mounts, func(m struct{ Type, Name string }) bool { return m.Type == "volume" && m.Name == volume })
}

// patientDocker waits as long as it takes: measuring volumes and stopping containers can be slow.
func (s *server) patientDocker(ctx context.Context, method, path string, v any) error {
	c := &http.Client{Transport: s.docker.Transport}
	r, err := http.NewRequestWithContext(ctx, method, "http://docker"+path, nil)
	if err != nil {
		return err
	}
	res, err := c.Do(r)
	if err != nil {
		return err
	}
	defer res.Body.Close()
	if res.StatusCode >= 400 {
		var m struct{ Message string }
		json.NewDecoder(res.Body).Decode(&m)
		return errors.New(m.Message)
	}
	if v == nil {
		return nil
	}
	return json.NewDecoder(res.Body).Decode(v)
}

func (s *server) volumes(w http.ResponseWriter, r *http.Request) {
	var df struct {
		Volumes []struct {
			Name      string
			Labels    map[string]string
			UsageData struct{ Size int64 }
		}
	}
	var all []dockerContainer
	if err := errors.Join(s.patientDocker(r.Context(), "GET", "/system/df?type=volume", &df), s.patientDocker(r.Context(), "GET", "/containers/json?all=1", &all)); err != nil {
		fail(w, 500, err)
		return
	}
	out := []volumeInfo{}
	for _, v := range df.Volumes {
		_, anonymous := v.Labels["com.docker.volume.anonymous"]
		i := volumeInfo{Name: v.Name, Size: v.UsageData.Size, Project: v.Labels["com.docker.compose.project"], Named: !anonymous, UsedBy: []string{}}
		for _, c := range all {
			if c.uses(v.Name) && len(c.Names) > 0 {
				i.UsedBy = append(i.UsedBy, strings.TrimPrefix(c.Names[0], "/"))
				i.Running = i.Running || c.State == "running"
			}
		}
		out = append(out, i)
	}
	writeJSON(w, out)
}

var volumeName = regexp.MustCompile(`^[a-zA-Z0-9][a-zA-Z0-9_.-]*$`)

// volumesDir is where Docker keeps its volumes. Tests use a folder of their own.
var volumesDir = "/data/docker/volumes"

func volumeDir(name string) (string, error) {
	if !volumeName.MatchString(name) {
		return "", errors.New("that is not a volume name")
	}
	d := filepath.Join(volumesDir, name)
	if st, err := os.Lstat(d + "/_data"); err != nil || !st.IsDir() {
		return "", fmt.Errorf("the volume %s has no files here", name)
	}
	return d, nil
}

// quiet stops the containers that use a volume and returns what starts them again, so that a
// database isn't copied in the middle of a change.
func (s *server) quiet(volume string) (func(), error) {
	ctx := context.Background() // containers must come back even if the app goes away
	var all []dockerContainer
	if err := s.patientDocker(ctx, "GET", "/containers/json", &all); err != nil {
		return nil, err
	}
	var stopped []string
	again := func() {
		for _, id := range slices.Backward(stopped) {
			if err := s.patientDocker(ctx, "POST", "/containers/"+id+"/start", nil); err != nil {
				log.Printf("volume %s: cannot start %.12s again: %v", volume, id, err)
			}
		}
	}
	for _, c := range all {
		if c.uses(volume) {
			if err := s.patientDocker(ctx, "POST", "/containers/"+c.ID+"/stop", nil); err != nil {
				again()
				return nil, err
			}
			stopped = append(stopped, c.ID)
		}
	}
	return again, nil
}

func (s *server) backupVolume(w http.ResponseWriter, r *http.Request) {
	dir, err := volumeDir(r.PathValue("name"))
	if err != nil {
		fail(w, 404, err)
		return
	}
	again, err := s.quiet(r.PathValue("name"))
	if err != nil {
		fail(w, 500, err)
		return
	}
	defer again()
	w.Header().Set("Content-Type", "application/gzip")
	if err := packVolume(r.Context(), dir, w); err != nil {
		log.Printf("volume backup: %v", err)
		panic(http.ErrAbortHandler) // breaks the connection, so the app doesn't take half a file for a whole one
	}
}

func packVolume(ctx context.Context, dir string, w io.Writer) error {
	c := exec.CommandContext(ctx, "tar", "--numeric-owner", "--xattrs", "-C", dir+"/_data", "-czf", "-", ".")
	c.Stdout = w
	return runTar(c)
}

func runTar(c *exec.Cmd) error {
	var msg strings.Builder
	c.Stderr = &msg
	if err := c.Run(); err != nil {
		lines := strings.Split(strings.TrimSpace(msg.String()), "\n")
		return fmt.Errorf("%w: %s", err, lines[0])
	}
	return nil
}

func (s *server) restoreVolume(w http.ResponseWriter, r *http.Request) {
	name := r.PathValue("name")
	dir, err := volumeDir(name)
	if err != nil {
		fail(w, 404, err)
		return
	}
	if err := unpackVolume(r.Context(), dir, r.Body); err != nil {
		fail(w, 400, fmt.Errorf("this file can't be restored, and nothing was changed: %w", err))
		return
	}
	again, err := s.quiet(name)
	if err != nil {
		os.RemoveAll(dir + "/_new")
		fail(w, 500, err)
		return
	}
	defer again()
	if err := swapVolume(dir); err != nil {
		fail(w, 500, err)
		return
	}
	w.WriteHeader(204)
}

// unpackVolume puts the files next to the old ones, which stay untouched until all is well.
func unpackVolume(ctx context.Context, dir string, from io.Reader) (err error) {
	fresh := dir + "/_new"
	if err := os.RemoveAll(fresh); err != nil {
		return err
	}
	if err := os.Mkdir(fresh, 0o755); err != nil {
		return err
	}
	defer func() {
		if err != nil {
			os.RemoveAll(fresh)
		}
	}()
	c := exec.CommandContext(ctx, "tar", "--numeric-owner", "--xattrs", "-C", fresh, "-xpzf", "-")
	c.Stdin = from
	if err := runTar(c); err != nil {
		return err
	}
	return filepath.WalkDir(fresh, func(_ string, d os.DirEntry, err error) error {
		if err != nil {
			return err
		}
		// A device file would open the phone's hardware to a container.
		if d.Type()&os.ModeDevice != 0 {
			return errors.New("it contains a device file")
		}
		return nil
	})
}

func swapVolume(dir string) error {
	old := dir + "/_old"
	if err := os.RemoveAll(old); err != nil {
		return err
	}
	if err := os.Rename(dir+"/_data", old); err != nil {
		return err
	}
	if err := os.Rename(dir+"/_new", dir+"/_data"); err != nil {
		return errors.Join(err, os.Rename(old, dir+"/_data"))
	}
	return os.RemoveAll(old)
}

// mendVolumes finishes what a crash in swapVolume left. Runs before Docker does.
func mendVolumes() {
	olds, _ := filepath.Glob(volumesDir + "/*/_old")
	for _, old := range olds {
		data := filepath.Dir(old) + "/_data"
		if _, err := os.Lstat(data); errors.Is(err, os.ErrNotExist) {
			os.Rename(old, data)
		} else {
			os.RemoveAll(old)
		}
	}
	news, _ := filepath.Glob(volumesDir + "/*/_new")
	for _, n := range news {
		os.RemoveAll(n)
	}
}
