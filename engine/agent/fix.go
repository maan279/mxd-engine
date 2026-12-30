package main

import (
	"bytes"
	"io"
	"os"
	"os/exec"
	"regexp"
	"strings"
	"sync"
)

// A fix is what the engine changes before it runs a failed command again.
type fix struct {
	note string
	env  []string // extra environment for the retry
	pkg  string   // Alpine command to install, e.g. "make"
}

var (
	reNoArch  = regexp.MustCompile(`no matching manifest for linux/arm64|does not match the (?:specified|detected host) platform|no match for platform in manifest|image with reference .* was found but does not (?:match|provide) the specified platform`)
	reMissing = regexp.MustCompile(`(?m)(?:sh|bash|ash): (?:line \d+: )?([A-Za-z0-9._+-]+): (?:command )?not found|exec: "([A-Za-z0-9._+-]+)": executable file not found in \$PATH$`)
)

// diagnose looks at a failed command's output and says what to change, if anything.
// Failures inside a container are not ours to fix by installing engine packages.
func diagnose(out string) *fix {
	if reNoArch.MatchString(out) {
		return &fix{
			note: "This image has no ARM64 version. Running the PC (amd64) version with CPU emulation, which is slower.",
			env:  []string{"DOCKER_DEFAULT_PLATFORM=linux/amd64"},
		}
	}
	if strings.Contains(out, "OCI runtime") || strings.Contains(out, "failed to solve") {
		return nil
	}
	if m := reMissing.FindStringSubmatch(out); m != nil {
		name := m[1]
		if name == "" {
			name = m[2]
		}
		return &fix{note: "Installing the missing tool " + name + ".", pkg: name}
	}
	return nil
}

func installCommand(name string, w io.Writer) error {
	c := exec.Command("/usr/lib/berth/install-tool", name)
	c.Stdout, c.Stderr = w, w
	return c.Run()
}

// tail keeps the last part of the output for diagnosis without holding it all.
type tail struct {
	mu  sync.Mutex
	buf []byte
}

const tailMax = 32 << 10

func (t *tail) Write(p []byte) (int, error) {
	t.mu.Lock()
	defer t.mu.Unlock()
	t.buf = append(t.buf, p...)
	if len(t.buf) > tailMax {
		t.buf = append([]byte(nil), t.buf[len(t.buf)-tailMax:]...)
	}
	return len(p), nil
}

func (t *tail) String() string { t.mu.Lock(); defer t.mu.Unlock(); return string(bytes.Clone(t.buf)) }

type runner func(env []string, out io.Writer) int

// runWithFixes runs a command and, while it fails for a reason we know how to fix,
// applies the fix and runs it again. Each fix is tried once.
func runWithFixes(run runner, install func(string, io.Writer) error, out io.Writer) int {
	var env []string
	tried := map[string]bool{}
	for {
		t := &tail{}
		code := run(env, io.MultiWriter(out, t))
		if code == 0 {
			return 0
		}
		f := diagnose(t.String())
		if f == nil || tried[f.note] {
			return code
		}
		tried[f.note] = true
		io.WriteString(out, "\n[berth] "+f.note+"\n")
		if f.pkg != "" {
			if err := install(f.pkg, out); err != nil {
				io.WriteString(out, "[berth] No package provides "+f.pkg+".\n")
				return code
			}
		}
		env = append(env, f.env...)
	}
}

// fixRunMain backs the terminal's docker command for pulls and builds, where output is plain text.
func fixRunMain(argv []string) int {
	if len(argv) == 0 {
		return 2
	}
	return runWithFixes(func(env []string, out io.Writer) int {
		c := exec.Command(argv[0], argv[1:]...)
		c.Env = append(os.Environ(), env...)
		c.Stdin, c.Stdout, c.Stderr = os.Stdin, out, out
		return exitCode(c.Run())
	}, installCommand, os.Stdout)
}

func exitCode(err error) int {
	if err == nil {
		return 0
	}
	if e, ok := err.(*exec.ExitError); ok && e.ExitCode() >= 0 {
		return e.ExitCode()
	}
	return 127
}
