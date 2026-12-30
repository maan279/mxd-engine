package main

import (
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"syscall"
)

const realRunc = "/usr/local/bin/runc"

// kernelGaps is what the phone's kernel was built without.
type kernelGaps struct {
	pid, ipc, user, pids bool
	users                bool // Android drops the traffic of users from 10000 up: see users.go
	helper               bool // the helper in users.go runs
}

func findGaps() kernelGaps {
	missing := func(p string) bool { _, err := os.Stat(p); return err != nil }
	c, _ := os.ReadFile("/sys/fs/cgroup/cgroup.controllers")
	return kernelGaps{
		pid:    missing("/proc/self/ns/pid"),
		ipc:    missing("/proc/self/ns/ipc"),
		user:   missing("/proc/self/ns/user"),
		pids:   !slices.Contains(strings.Fields(string(c)), "pids"),
		users:  !missing(usersFlag),
		helper: !missing(usersSock),
	}
}

// runcMain stands in for runc. Docker and BuildKit ask for a fully separated container;
// this takes out the parts the kernel can't do, puts protections in their place, and hands over.
func runcMain(args []string) {
	if bundle := bundleOf(args); bundle != "" {
		if err := maskBundle(bundle, findGaps()); err != nil {
			fmt.Fprintln(os.Stderr, "mxd: cannot prepare the container:", err)
			os.Exit(1)
		}
	}
	err := syscall.Exec(realRunc, append([]string{"runc"}, args...), os.Environ())
	fmt.Fprintln(os.Stderr, "mxd: cannot start runc:", err)
	os.Exit(1)
}

// bundleOf returns the bundle folder when this call creates a container.
func bundleOf(args []string) string {
	creates, bundle := false, ""
	for i, a := range args {
		switch {
		case a == "create" || a == "run":
			creates = true
		case (a == "--bundle" || a == "-b" || a == "-bundle") && i+1 < len(args):
			bundle = args[i+1]
		case strings.HasPrefix(a, "--bundle="):
			bundle = strings.TrimPrefix(a, "--bundle=")
		}
	}
	if !creates {
		return ""
	}
	if bundle == "" {
		bundle, _ = os.Getwd()
	}
	return bundle
}

func maskBundle(bundle string, g kernelGaps) error {
	path := filepath.Join(bundle, "config.json")
	b, err := os.ReadFile(path)
	if err != nil {
		return err
	}
	d := json.NewDecoder(strings.NewReader(string(b)))
	d.UseNumber()
	var spec map[string]any
	if err := d.Decode(&spec); err != nil {
		return err
	}
	root := filepath.Join(bundle, "rootfs")
	if r, ok := obj(spec["root"])["path"].(string); ok {
		root = r
		if !filepath.IsAbs(r) {
			root = filepath.Join(bundle, r)
		}
	}
	maskSpec(spec, g, usesArm64Loader(root))
	if linux := obj(spec["linux"]); linux != nil && g.pid && g.helper && wantsProcess1(root) {
		sayProcess1(filterIn(linux))
	}
	out, err := json.Marshal(spec)
	if err != nil {
		return err
	}
	return os.WriteFile(path, out, 0o644)
}

func obj(v any) map[string]any { m, _ := v.(map[string]any); return m }
func list(v any) []any         { l, _ := v.([]any); return l }

func usesArm64Loader(root string) bool {
	for _, p := range []string{"lib/ld-linux-aarch64.so.1", "lib/ld-musl-aarch64.so.1", "usr/lib/ld-linux-aarch64.so.1"} {
		if _, err := os.Lstat(filepath.Join(root, p)); err == nil {
			return true
		}
	}
	return false
}

// hiddenFrom names the group that hidepid makes an exception for. By default that is group 0,
// which is where a container root belongs, so it has to be a group nobody uses.
const hiddenFrom = "gid=2147483646"

const shimPath = "/usr/lib/mxd/libsysvshm.so"

func maskSpec(spec map[string]any, g kernelGaps, arm64 bool) {
	linux := obj(spec["linux"])
	if linux == nil {
		return
	}
	// A container that joins another one's process list, or the phone's, is meant to reach it.
	ownList := slices.ContainsFunc(list(linux["namespaces"]), func(n any) bool { return obj(n)["type"] == "pid" && obj(n)["path"] == nil })
	drop := map[string]bool{"pid": g.pid, "ipc": g.ipc, "user": g.user}
	linux["namespaces"] = slices.DeleteFunc(list(linux["namespaces"]), func(n any) bool {
		t, _ := obj(n)["type"].(string)
		return drop[t]
	})
	if g.pids {
		delete(obj(linux["resources"]), "pids")
	}
	if g.ipc {
		// Message queues and System V memory are missing from the kernel along with their namespace.
		spec["mounts"] = slices.DeleteFunc(list(spec["mounts"]), func(m any) bool { return obj(m)["type"] == "mqueue" })
		for k := range obj(linux["sysctl"]) {
			if strings.HasPrefix(k, "kernel.shm") || strings.HasPrefix(k, "kernel.msg") || k == "kernel.sem" || strings.HasPrefix(k, "fs.mqueue.") {
				delete(obj(linux["sysctl"]), k)
			}
		}
		if p := obj(spec["process"]); arm64 && p != nil {
			// A small library gives programs such as PostgreSQL the shared memory calls they need.
			const inside = "/run/.mxd-sysvshm.so"
			spec["mounts"] = append(list(spec["mounts"]), map[string]any{
				"destination": inside, "type": "bind", "source": shimPath, "options": []any{"bind", "ro", "nosuid", "nodev"},
			})
			env, found := list(p["env"]), false
			for i, e := range env {
				if s, _ := e.(string); strings.HasPrefix(s, "LD_PRELOAD=") {
					env[i], found = s+":"+inside, true
				}
			}
			if !found {
				env = append(env, "LD_PRELOAD="+inside)
			}
			p["env"] = env
		}
	}
	if g.pid {
		// Containers share the phone's process list. Hide what isn't theirs...
		for _, m := range list(spec["mounts"]) {
			if mm := obj(m); mm["type"] == "proc" {
				mm["options"] = append(list(mm["options"]), "hidepid=2", hiddenFrom)
			}
		}
		// ...and refuse the calls that would hit the whole phone.
		linux["seccomp"] = guardSeccomp(obj(linux["seccomp"]))
		if g.helper && ownList {
			askAboutSignals(filterIn(linux))
		}
	}
	if g.users && g.helper {
		askAboutSockets(filterIn(linux))
	}
}

// filterIn returns the container's filter, and makes one that allows everything if there is none.
func filterIn(linux map[string]any) map[string]any {
	if s := obj(linux["seccomp"]); s != nil {
		return s
	}
	s := map[string]any{"defaultAction": "SCMP_ACT_ALLOW"}
	linux["seccomp"] = s
	return s
}

// phoneWide calls act on the whole phone, so no container gets them.
var phoneWide = []any{"reboot", "kexec_load", "kexec_file_load", "init_module", "finit_module", "delete_module"}

const (
	errPERM   = 1
	allOnes32 = 0xffffffff
)

// guardSeccomp blocks kill(-1), which signals every process, and reboot. With its own process
// list a container could only hurt itself with those; here they would reach the phone.
func guardSeccomp(s map[string]any) map[string]any {
	if s == nil {
		// Privileged containers have no filter, so give them one that allows everything else.
		return map[string]any{
			"defaultAction": "SCMP_ACT_ALLOW",
			"syscalls": []any{
				map[string]any{"names": phoneWide, "action": "SCMP_ACT_ERRNO", "errnoRet": errPERM},
				map[string]any{"names": []any{"kill"}, "action": "SCMP_ACT_ERRNO", "errnoRet": errPERM,
					"args": []any{map[string]any{"index": 0, "value": allOnes32, "valueTwo": allOnes32, "op": "SCMP_CMP_MASKED_EQ"}}},
			},
		}
	}
	allowsKill := false
	var rules []any
	for _, r := range list(s["syscalls"]) {
		m := obj(r)
		names := list(m["names"])
		kept := slices.DeleteFunc(slices.Clone(names), func(n any) bool { return n == "kill" || slices.Contains(phoneWide, n) })
		if m["action"] == "SCMP_ACT_ALLOW" && slices.Contains(names, any("kill")) {
			allowsKill = true
		}
		if len(kept) > 0 {
			m["names"] = kept
			rules = append(rules, m)
		}
	}
	if allowsKill {
		// The filter only knows "allow". "Not -1" means at least one of the 32 bits is zero.
		for bit := range 32 {
			rules = append(rules, map[string]any{"names": []any{"kill"}, "action": "SCMP_ACT_ALLOW",
				"args": []any{map[string]any{"index": 0, "value": 1 << bit, "valueTwo": 0, "op": "SCMP_CMP_MASKED_EQ"}}})
		}
	}
	s["syscalls"] = rules
	return s
}
