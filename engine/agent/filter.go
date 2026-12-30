package main

import (
	"bytes"
	"encoding/json"
	"io"
	"net"
	"net/http"
	"os"
	"regexp"
	"slices"
	"strconv"
	"strings"
)

// Docker refuses to create a container that asks for a limit the kernel can't enforce.
// On a phone, Android keeps the processor controller for itself, so an ordinary compose file
// with "cpus" would fail. The filter drops such limits and lets the container run.

var createPath = regexp.MustCompile(`^(/v[0-9.]+)?/containers/(create|[^/]+/update)$`)

func dropLimits(body []byte, controllers []string) []byte {
	var m map[string]json.RawMessage
	if json.Unmarshal(body, &m) != nil {
		return body
	}
	drop := map[string][]string{
		"cpu":    {"NanoCpus", "CpuQuota", "CpuPeriod", "CpuShares", "CpuRealtimePeriod", "CpuRealtimeRuntime"},
		"cpuset": {"CpusetCpus", "CpusetMems"},
		"io":     {"BlkioWeight", "BlkioWeightDevice", "BlkioDeviceReadBps", "BlkioDeviceWriteBps", "BlkioDeviceReadIOps", "BlkioDeviceWriteIOps"},
		"pids":   {"PidsLimit"},
		"memory": {"Memory", "MemorySwap", "MemoryReservation", "MemorySwappiness", "OomKillDisable"},
	}
	clean := func(o map[string]json.RawMessage) {
		for c, keys := range drop {
			if !slices.Contains(controllers, c) {
				for _, k := range keys {
					delete(o, k)
				}
			}
		}
	}
	if raw, ok := m["HostConfig"]; ok {
		var h map[string]json.RawMessage
		if json.Unmarshal(raw, &h) != nil || h == nil {
			return body
		}
		clean(h)
		m["HostConfig"], _ = json.Marshal(h)
	} else {
		clean(m) // the update call has the limits at the top level
	}
	out, err := json.Marshal(m)
	if err != nil {
		return body
	}
	return out
}

func limitFilter(next http.Handler, controllers []string) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Method == "POST" && createPath.MatchString(r.URL.Path) {
			b, err := io.ReadAll(http.MaxBytesReader(w, r.Body, 16<<20))
			if err != nil {
				fail(w, 400, err)
				return
			}
			b = dropLimits(b, controllers)
			r.Body = io.NopCloser(bytes.NewReader(b))
			r.ContentLength = int64(len(b))
			r.Header.Set("Content-Length", strconv.Itoa(len(b)))
		}
		next.ServeHTTP(w, r)
	})
}

func controllersIn(cgroup string) []string {
	b, _ := os.ReadFile(cgroup + "/cgroup.controllers")
	return strings.Fields(string(b))
}

// serveFiltered offers the usual Docker socket in front of the real one.
func serveFiltered(public, private string) error {
	os.Remove(public)
	l, err := net.Listen("unix", public)
	if err != nil {
		return err
	}
	os.Chmod(public, 0o660)
	return http.Serve(l, limitFilter(dockerProxy(private), controllersIn("/sys/fs/cgroup")))
}
