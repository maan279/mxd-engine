package main

import (
	"bytes"
	"errors"
	"fmt"
	"log"
	"os"
	"path/filepath"
	"syscall"
)

const (
	officialDockerd = "/usr/local/bin/dockerd"
	adaptedDockerd  = "/data/.native/dockerd"
)

// Docker's builder reports which process list containerd lives in, and gives up when the kernel
// has no such thing. This name has the same length and always exists, and nothing compares the
// answer. The only other use of the text is for "--pid container:", which runc.go takes out.
var pidPath, stillThere = []byte("/proc/%d/ns/pid"), []byte("/proc/%d/ns/mnt")

// adaptDockerd saves a copy of dockerd with that one name changed. It is made again after an update.
func adaptDockerd(from, to, version string) error {
	if have, err := os.ReadFile(to + ".version"); err == nil && string(have) == version {
		return nil
	}
	b, err := os.ReadFile(from)
	if err != nil {
		return err
	}
	if !bytes.Contains(b, pidPath) {
		return errors.New("this version of Docker doesn't look for process lists in the known way")
	}
	os.Remove(to + ".version")
	os.MkdirAll(filepath.Dir(to), 0o700)
	if err := os.WriteFile(to+".tmp", bytes.ReplaceAll(b, pidPath, stillThere), 0o755); err != nil {
		return err
	}
	if err := os.Rename(to+".tmp", to); err != nil {
		return err
	}
	return os.WriteFile(to+".version", []byte(version), 0o600)
}

func dockerdMain(args []string) {
	mendVolumes()
	path := officialDockerd
	if findGaps().pid {
		version, _ := os.ReadFile("/etc/mxd-version")
		if err := adaptDockerd(path, adaptedDockerd, string(version)); err != nil {
			log.Print("using dockerd as it is: ", err)
		} else {
			path = adaptedDockerd
		}
	}
	err := syscall.Exec(path, append([]string{"dockerd"}, args...), os.Environ())
	fmt.Fprintln(os.Stderr, "mxd: cannot start dockerd:", err)
	os.Exit(1)
}
