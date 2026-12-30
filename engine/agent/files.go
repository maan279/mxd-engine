package main

import (
	"errors"
	"io"
	"io/fs"
	"net/http"
	"os"
	"path"
	"path/filepath"
	"slices"
	"strings"
	"unicode/utf8"
)

const (
	maxText  = 256 << 10 // The app's editor gets slow with more.
	maxFiles = 500
	maxDepth = 5
)

// openProject opens a project's folder and the path inside it that the request names.
// Links that lead out of the folder are refused, because projects also come from the internet.
func (s *server) openProject(r *http.Request) (*os.Root, string, error) {
	dir, err := s.projectDir(r.PathValue("name"))
	if err != nil {
		return nil, "", err
	}
	p := r.URL.Query().Get("path")
	if p == "" {
		p = "compose.yaml"
	}
	if !filepath.IsLocal(p) {
		return nil, "", errors.New("path must stay inside the project")
	}
	if r.Method == "PUT" {
		if err := os.MkdirAll(dir, 0o755); err != nil {
			return nil, "", err
		}
	}
	root, err := os.OpenRoot(dir)
	return root, filepath.Clean(p), err
}

type projectFile struct {
	Path string `json:"path"`
	Size int64  `json:"size"`
}

// listFiles goes level by level, so a big data folder can't push out the files at the top.
func (s *server) listFiles(w http.ResponseWriter, r *http.Request) {
	root, _, err := s.openProject(r)
	if err != nil {
		failFile(w, err)
		return
	}
	defer root.Close()
	files, more := []projectFile{}, false
	level := []string{"."}
	for depth := 0; len(level) > 0; depth++ {
		if depth == maxDepth {
			more = true
			break
		}
		var next []string
		for _, dir := range level {
			es, _ := fs.ReadDir(root.FS(), dir)
			for _, e := range es {
				p := path.Join(dir, e.Name())
				if e.IsDir() {
					if !slices.Contains([]string{".git", "node_modules", "__pycache__", ".venv"}, e.Name()) {
						next = append(next, p)
					}
					continue
				}
				if dir == "." && (e.Name() == ".source" || strings.HasPrefix(e.Name(), ".install.")) {
					continue
				}
				i, err := root.Stat(p)
				if err != nil || !i.Mode().IsRegular() {
					continue
				}
				if len(files) == maxFiles {
					more = true
					break
				}
				files = append(files, projectFile{p, i.Size()})
			}
		}
		if len(files) == maxFiles {
			more = more || len(next) > 0
			break
		}
		level = next
	}
	writeJSON(w, map[string]any{"files": files, "more": more})
}

var errNotFile = errors.New("This is not a file")

func (s *server) readFile(w http.ResponseWriter, r *http.Request) {
	root, p, err := s.openProject(r)
	if err != nil {
		failFile(w, err)
		return
	}
	defer root.Close()
	i, err := root.Stat(p)
	if err == nil && !i.Mode().IsRegular() {
		err = errNotFile
	}
	if err != nil {
		failFile(w, err)
		return
	}
	if i.Size() > maxText {
		fail(w, 413, errors.New("This file is too big for the editor. Use nano in the terminal"))
		return
	}
	b, err := root.ReadFile(p)
	if err != nil {
		failFile(w, err)
		return
	}
	// Saving anything else as text would damage it.
	if !utf8.Valid(b) || slices.Contains(b, 0) {
		fail(w, 415, errors.New("This is not a text file"))
		return
	}
	w.Write(b)
}

// writeFile changes a file in place. A container that mounts this one file would go on
// reading the old one if it was replaced, and its owner and rights would be lost.
func (s *server) writeFile(w http.ResponseWriter, r *http.Request) {
	b, err := io.ReadAll(http.MaxBytesReader(w, r.Body, 64<<20))
	if err != nil {
		fail(w, 400, err)
		return
	}
	root, p, err := s.openProject(r)
	if err != nil {
		failFile(w, err)
		return
	}
	defer root.Close()
	if i, e := root.Stat(p); e == nil && !i.Mode().IsRegular() {
		failFile(w, errNotFile)
		return
	}
	if err = root.MkdirAll(filepath.Dir(p), 0o755); err == nil {
		err = overwrite(root, p, b)
	}
	if err != nil {
		failFile(w, err)
		return
	}
	w.WriteHeader(204)
}

// overwrite puts the old text back when the new one doesn't fit on the disk.
func overwrite(root *os.Root, p string, b []byte) error {
	f, err := root.OpenFile(p, os.O_RDWR|os.O_CREATE, 0o644)
	if err != nil {
		return err
	}
	defer f.Close()
	old, err := io.ReadAll(f)
	if err != nil {
		return err
	}
	put := func(b []byte) error {
		if _, err := f.WriteAt(b, 0); err != nil {
			return err
		}
		if err := f.Truncate(int64(len(b))); err != nil {
			return err
		}
		return f.Sync()
	}
	if err := put(b); err != nil {
		return errors.Join(err, put(old))
	}
	return nil
}

func failFile(w http.ResponseWriter, err error) {
	switch {
	case errors.Is(err, fs.ErrNotExist):
		fail(w, 404, err)
	case strings.Contains(err.Error(), "escapes from parent"):
		fail(w, 400, errors.New("This is a link to a file outside the project, so it stays closed"))
	default:
		fail(w, 400, err)
	}
}
