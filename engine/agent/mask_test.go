package main

import (
	"encoding/json"
	"os"
	"slices"
	"strings"
	"testing"
)

const testSpec = `{"process":{"env":["A=1"]},"mounts":[{"destination":"/proc","type":"proc","options":["nosuid"]},{"destination":"/dev/mqueue","type":"mqueue"}],
"linux":{"namespaces":[{"type":"pid"},{"type":"ipc"},{"type":"network"},{"type":"mount"}],"resources":{"pids":{"limit":5},"memory":{"limit":9007199254740993}}
,"seccomp":{"defaultAction":"SCMP_ACT_ERRNO","syscalls":[{"names":["read","kill"],"action":"SCMP_ACT_ALLOW"},{"names":["reboot"],"action":"SCMP_ACT_ALLOW"}]}}}`

func parseSpec(t *testing.T, s string) map[string]any {
	d := json.NewDecoder(strings.NewReader(s))
	d.UseNumber()
	var m map[string]any
	if err := d.Decode(&m); err != nil {
		t.Fatal(err)
	}
	return m
}

func TestMaskSpec(t *testing.T) {
	m := parseSpec(t, testSpec)
	maskSpec(m, kernelGaps{pid: true, ipc: true, user: true, pids: true}, true)
	b, _ := json.Marshal(m)
	s := string(b)
	for _, gone := range []string{`"type":"pid"`, `"type":"ipc"`, "mqueue", `"pids"`, "reboot"} {
		if strings.Contains(s, gone) {
			t.Errorf("%s is still there: %s", gone, s)
		}
	}
	for _, kept := range []string{`"type":"network"`, "hidepid=2", "LD_PRELOAD=/run/.mxd-sysvshm.so", "9007199254740993", "A=1"} {
		if !strings.Contains(s, kept) {
			t.Errorf("%s is missing: %s", kept, s)
		}
	}
}

func TestMaskSpecLeavesCapableKernelsAlone(t *testing.T) {
	m, want := parseSpec(t, testSpec), parseSpec(t, testSpec)
	maskSpec(m, kernelGaps{}, true)
	a, _ := json.Marshal(m)
	b, _ := json.Marshal(want)
	if string(a) != string(b) {
		t.Errorf("changed: %s", a)
	}
}

// allows works out what the filter says about kill(pid), the way the kernel does.
func allows(s map[string]any, pid int32) bool {
	for _, r := range list(s["syscalls"]) {
		m := obj(r)
		if !slices.Contains(list(m["names"]), any("kill")) {
			continue
		}
		match := true
		for _, a := range list(m["args"]) {
			am := obj(a)
			match = match && uint64(uint32(pid))&uint64(am["value"].(int)) == uint64(am["valueTwo"].(int))
		}
		if match {
			return m["action"] == "SCMP_ACT_ALLOW"
		}
	}
	return s["defaultAction"] == "SCMP_ACT_ALLOW"
}

func TestKillEverythingIsRefused(t *testing.T) {
	normal := guardSeccomp(obj(obj(parseSpec(t, testSpec)["linux"])["seccomp"]))
	for name, s := range map[string]map[string]any{"normal": normal, "privileged": guardSeccomp(nil)} {
		if allows(s, -1) {
			t.Errorf("%s: kill(-1) is allowed", name)
		}
		for _, pid := range []int32{0, 1, 2, 4711, -2, -4711, 1 << 30, -1 << 31, 1<<31 - 1} {
			if !allows(s, pid) {
				t.Errorf("%s: kill(%d) is refused", name, pid)
			}
		}
	}
}

func TestBundleOf(t *testing.T) {
	for in, want := range map[string]string{
		"--root /x --log-format json create --bundle /b --pid-file p id": "/b",
		"--log=x run --bundle=/c --keep id":                              "/c",
		"--root /x delete --force id":                                    "",
	} {
		if got := bundleOf(strings.Fields(in)); got != want {
			t.Errorf("%s: %q", in, got)
		}
	}
}

func TestDropLimits(t *testing.T) {
	in := `{"Image":"x","HostConfig":{"NanoCpus":500000000,"Memory":67108864,"PidsLimit":50,"BlkioWeight":0,"Binds":["a:b"]}}`
	got := string(dropLimits([]byte(in), []string{"memory", "io"}))
	if strings.Contains(got, "NanoCpus") || strings.Contains(got, "PidsLimit") || !strings.Contains(got, `"Memory":67108864`) || !strings.Contains(got, "a:b") {
		t.Error(got)
	}
	if got := string(dropLimits([]byte(`{"CpuQuota":5,"RestartPolicy":{}}`), nil)); got != `{"RestartPolicy":{}}` {
		t.Error(got)
	}
	if !createPath.MatchString("/v1.52/containers/create") || !createPath.MatchString("/containers/ab/update") || createPath.MatchString("/containers/ab/start") {
		t.Error("wrong calls are filtered")
	}
}

func TestAdaptDockerd(t *testing.T) {
	d := t.TempDir()
	from, to := d+"/a", d+"/x/b"
	os.WriteFile(from, []byte("\x00..//proc/%d/ns/pid/proc/%d/ns/net"), 0o755)
	for range 2 {
		if err := adaptDockerd(from, to, "1"); err != nil {
			t.Fatal(err)
		}
	}
	if b, _ := os.ReadFile(to); string(b) != "\x00..//proc/%d/ns/mnt/proc/%d/ns/net" {
		t.Errorf("%q", b)
	}
	os.WriteFile(from, []byte("other"), 0o755)
	if adaptDockerd(from, to, "2") == nil {
		t.Error("a dockerd without the name was accepted")
	}
}
