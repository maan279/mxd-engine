package main

import (
	"encoding/json"
	"net/http"
	"os"
	"path/filepath"
	"runtime"
	"strconv"
	"strings"
	"time"
)

// Live use of memory and processor, straight from the kernel. Docker's own stats call takes
// more than a second for each container, which is too slow and too costly for a phone's screen.

const dockerCgroup = "/sys/fs/cgroup/docker"

type containerUse struct {
	Memory int64 `json:"memory"` // bytes, without files the kernel can drop at any time
	CPU    int64 `json:"cpu"`    // microseconds of processor time since the start
}

func field(file, name string) int64 {
	b, _ := os.ReadFile(file)
	for l := range strings.Lines(string(b)) {
		if v, ok := strings.CutPrefix(l, name+" "); ok {
			n, _ := strconv.ParseInt(strings.TrimSpace(v), 10, 64)
			return n
		}
	}
	return 0
}

func containerUses(root string) map[string]containerUse {
	uses := map[string]containerUse{}
	dirs, _ := filepath.Glob(root + "/*/memory.current")
	for _, f := range dirs {
		d := filepath.Dir(f)
		b, err := os.ReadFile(f)
		if err != nil {
			continue // it just ended
		}
		now, _ := strconv.ParseInt(strings.TrimSpace(string(b)), 10, 64)
		uses[filepath.Base(d)] = containerUse{
			Memory: max(0, now-field(d+"/memory.stat", "inactive_file")),
			CPU:    field(d+"/cpu.stat", "usage_usec"),
		}
	}
	return uses
}

func (s *server) stats(w http.ResponseWriter, _ *http.Request) {
	w.Header().Set("Content-Type", "application/json")
	json.NewEncoder(w).Encode(map[string]any{
		"time": time.Now().UnixMicro(), "cpus": runtime.NumCPU(), "containers": containerUses(dockerCgroup),
	})
}
