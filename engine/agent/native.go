package main

import (
	"encoding/json"
	"errors"
	"fmt"
	"log"
	"os"
	"os/exec"
	"os/signal"
	"path/filepath"
	"strconv"
	"strings"
	"syscall"
	"time"

	"golang.org/x/sys/unix"
)

// Native mode runs the engine's system straight on the phone's kernel. The app starts this
// program through su. Everything it sets up (mounts, loop devices, network) belongs to its own
// namespaces and is gone when it ends. It writes nothing outside the app's folder.

const phoneCgroup = "/sys/fs/cgroup/mxd"

// The engine's own network. An unusual range, so it does not hide anything on the user's Wi-Fi.
// The helper always answers name lookups on .3, see rootfs/usr/lib/mxd/init.
const engineNet = "10.213.77.0/24"

func nativeMain(args []string) int {
	if len(args) < 2 {
		fmt.Fprintln(os.Stderr, "usage: native start|attach|stop|check DIR")
		return 2
	}
	dir := args[1]
	switch args[0] {
	case "check":
		c := checkPhone()
		for _, s := range androidDNS() {
			if dnsCandidates([]string{s}, nil)[0] == s && dnsAnswers(s) {
				c.NameServers++
			}
		}
		json.NewEncoder(os.Stdout).Encode(c)
		return 0
	case "stop":
		stopNative()
		return 0
	case "attach":
		return attachNative(dir, os.Stdin, os.Stdout)
	case "start":
		if os.Getenv("MXD_STAGE") == "" {
			// Everything after this happens in a private mount namespace.
			c := exec.Command("/proc/self/exe", append([]string{"native"}, args...)...)
			c.Env = append(os.Environ(), "MXD_STAGE=2")
			c.Stdout, c.Stderr = os.Stdout, os.Stderr
			// The app's line to the engine, see holder.go.
			c.Stdin = os.Stdin
			c.SysProcAttr = &syscall.SysProcAttr{Unshareflags: syscall.CLONE_NEWNS, Setpgid: true}
			code := exitCode(c.Run())
			removeCgroup()
			return code
		}
		if os.Getenv("MXD_STAGE") == "3" {
			fmt.Fprintln(os.Stderr, "FATAL", enterSystem(dir))
			return 1
		}
		if err := startNative(dir); err != nil {
			fmt.Fprintln(os.Stderr, "FATAL", err)
			return 1
		}
		return 0
	}
	return 2
}

// Check is what the app shows when it decides whether this phone can run containers directly.
type Check struct {
	Root        bool     `json:"root"`
	Missing     []string `json:"missing"` // without these, native mode can't work
	Masked      []string `json:"masked"`  // worked around
	Kernel      string   `json:"kernel"`
	Suitable    bool     `json:"suitable"`
	NameServers int      `json:"nameServers"` // of the phone's current network, that answer
}

func checkPhone() Check {
	c := Check{Root: os.Geteuid() == 0, Missing: []string{}, Masked: []string{}}
	var u unix.Utsname
	unix.Uname(&u)
	c.Kernel = unix.ByteSliceToString(u.Release[:])
	need := func(ok bool, name string) {
		if !ok {
			c.Missing = append(c.Missing, name)
		}
	}
	mask := func(p, name string) {
		if _, err := os.Stat(p); err != nil {
			c.Masked = append(c.Masked, name)
		}
	}
	exists := func(p string) bool { _, err := os.Stat(p); return err == nil }
	need(exists("/proc/self/ns/net"), "separate networks (NET_NS)")
	need(exists("/proc/self/ns/mnt"), "separate mounts")
	need(exists("/sys/fs/cgroup/cgroup.controllers"), "cgroup v2")
	fs, _ := os.ReadFile("/proc/filesystems")
	need(strings.Contains(string(fs), "\toverlay\n"), "overlay file system")
	need(strings.Contains(string(fs), "\text4\n"), "ext4 file system")
	need(exists("/dev/tun") || exists("/dev/net/tun"), "network tunnels (TUN)")
	need(exists("/dev/loop-control"), "loop devices")
	mask("/proc/self/ns/pid", "separate process lists (PID_NS)")
	mask("/proc/self/ns/ipc", "System V memory and message queues (IPC_NS)")
	c.Suitable = c.Root && len(c.Missing) == 0
	return c
}

// stopNative asks a running engine to stop, and ends whatever is left after 40 seconds.
func stopNative() {
	b, _ := os.ReadFile(phoneCgroup + "/supervisor/cgroup.procs")
	for _, p := range strings.Fields(string(b)) {
		// Only the program in charge: it needs its helpers for a clean stop.
		cmd, _ := os.ReadFile("/proc/" + p + "/cmdline")
		if pid, _ := strconv.Atoi(p); pid > 1 && strings.Contains(string(cmd), "\x00native\x00") {
			syscall.Kill(pid, syscall.SIGTERM)
		}
	}
	for i := 0; i < 80 && len(b) > 0; i++ {
		if ev, err := os.ReadFile(phoneCgroup + "/cgroup.events"); err != nil || strings.Contains(string(ev), "populated 0") {
			break
		}
		time.Sleep(500 * time.Millisecond)
	}
	cleanCgroup()
}

func cleanCgroup() {
	os.WriteFile(phoneCgroup+"/cgroup.kill", []byte("1"), 0)
	removeCgroup()
}

func removeCgroup() {
	for range 20 {
		var dirs []string
		filepath.WalkDir(phoneCgroup, func(p string, d os.DirEntry, err error) error {
			if err == nil && d.IsDir() {
				dirs = append(dirs, p)
			}
			return nil
		})
		for i := len(dirs) - 1; i >= 0; i-- {
			syscall.Rmdir(dirs[i])
		}
		if _, err := os.Stat(phoneCgroup); err != nil {
			return
		}
		time.Sleep(100 * time.Millisecond)
	}
}

func startNative(dir string) (err error) {
	check := checkPhone()
	if !check.Root {
		return errors.New("root access is needed")
	}
	if len(check.Missing) > 0 {
		return fmt.Errorf("this phone's kernel has no %s", strings.Join(check.Missing, ", "))
	}
	cfg, err := loadConfig(filepath.Join(dir, "native.json"))
	if err != nil {
		return err
	}
	stopNative()
	defer func() {
		// Ending every process also releases the mounts and loop devices.
		os.WriteFile(phoneCgroup+"/system/cgroup.kill", []byte("1"), 0)
	}()

	// Our own cgroup, so Android's app freezer and limits don't reach the engine.
	// Only memory accounting is switched on for the phone; the processor split stays Android's.
	os.WriteFile("/sys/fs/cgroup/cgroup.subtree_control", []byte("+memory"), 0)
	for _, d := range []string{"", "/supervisor", "/system"} {
		if err := os.MkdirAll(phoneCgroup+d, 0o755); err != nil {
			return fmt.Errorf("cannot create a control group: %w", err)
		}
	}
	for _, c := range controllersIn(phoneCgroup) {
		os.WriteFile(phoneCgroup+"/cgroup.subtree_control", []byte("+"+c), 0)
	}
	if err := os.WriteFile(phoneCgroup+"/supervisor/cgroup.procs", []byte("0"), 0); err != nil {
		return fmt.Errorf("cannot join a control group: %w", err)
	}
	os.WriteFile("/proc/self/oom_score_adj", []byte("-600"), 0)

	// Nothing we mount reaches the phone. What the phone mounts reaches us, so the shared folder
	// survives a restart of Android's storage.
	if err := unix.Mount("", "/", "", unix.MS_REC|unix.MS_SLAVE, ""); err != nil {
		return err
	}
	root := filepath.Join(dir, "mnt")
	os.MkdirAll(root, 0o700)
	sys, err := attachLoop(filepath.Join(dir, "system.img"), true)
	if err != nil {
		return fmt.Errorf("system image: %w", err)
	}
	defer sys.Close()
	if err := unix.Mount(sys.Name(), root, "ext4", unix.MS_RDONLY, ""); err != nil {
		return fmt.Errorf("cannot open the system image: %w", err)
	}
	data, err := attachLoop(filepath.Join(dir, "data.img"), false)
	if err != nil {
		return fmt.Errorf("data disk: %w", err)
	}
	defer data.Close()
	if err := makeDev(root+"/dev", data); err != nil {
		return err
	}
	if err := unix.Mount("run", root+"/run", "tmpfs", 0, "mode=755"); err != nil {
		return err
	}
	if err := unix.Mount("proc", root+"/proc", "proc", 0, ""); err != nil {
		return err
	}

	env := []string{"PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin", "HOME=/root"}
	storage := exec.Command("/bin/sh", "/usr/lib/mxd/storage", "/dev/mxd-data")
	storage.Env, storage.Dir, storage.Stdout, storage.Stderr = env, "/", os.Stdout, os.Stderr
	storage.SysProcAttr = &syscall.SysProcAttr{Chroot: root}
	if err := storage.Run(); err != nil {
		return errors.New("cannot prepare storage")
	}
	engineRoot := root + "/run/root"
	cfg.FixUsers = cfg.FixUsers || androidFiltersUsers()
	cfgBytes, _ := json.Marshal(cfg)
	os.MkdirAll(engineRoot+"/data/.native", 0o700)
	if err := os.WriteFile(engineRoot+"/data/.native/config.json", cfgBytes, 0o600); err != nil {
		return err
	}
	portsFile := engineRoot + "/data/.native/ports.json"
	os.Remove(portsFile)

	// Before the engine's system starts, because it takes a copy of the mounts.
	if phone, err := startPhoneShare(filepath.Join(dir, "phone"), phoneMount(engineRoot)); err != nil {
		log.Printf("phone folder: not available: %v", err)
	} else {
		phone.apply(cfg.Phone)
		go phone.follow(filepath.Join(dir, "native.json"))
	}

	// The engine's system gets its own network, name and view of control groups.
	cg, err := os.Open(phoneCgroup + "/system")
	if err != nil {
		return err
	}
	defer cg.Close()
	system := exec.Command("/proc/self/exe", "native", "start", engineRoot)
	system.Env, system.Dir, system.Stdout, system.Stderr = append(env, "MXD_STAGE=3"), "/", os.Stdout, os.Stderr
	system.SysProcAttr = &syscall.SysProcAttr{
		Setsid: true, UseCgroupFD: true, CgroupFD: int(cg.Fd()),
		Unshareflags: syscall.CLONE_NEWNET | syscall.CLONE_NEWUTS | syscall.CLONE_NEWNS | unix.CLONE_NEWCGROUP,
	}
	if err := system.Start(); err != nil {
		return fmt.Errorf("cannot start the engine's system: %w", err)
	}
	// The network helper answers the engine's name lookups with the phone's current DNS servers.
	// It reads them from here; the engine's own system keeps pointing at the helper.
	dnsFile := engineRoot + "/run/dns"
	if err := os.WriteFile(dnsFile, []byte(resolvConf(cfg.DNS)), 0o644); err != nil {
		return err
	}
	if err := unix.Mount(dnsFile, engineRoot+"/etc/resolv.conf", "", unix.MS_BIND, ""); err != nil {
		return fmt.Errorf("cannot set up name lookups: %w", err)
	}
	// Carries the engine's outgoing traffic as ordinary connections, like any app's.
	slirp := exec.Command("/usr/bin/slirp4netns", "--configure", "--mtu=65520", "--cidr="+engineNet, "--disable-host-loopback",
		"--netns-type=path", fmt.Sprintf("/proc/%d/ns/net", system.Process.Pid), "tap0")
	slirp.Env, slirp.Dir, slirp.Stdout, slirp.Stderr = env, "/", os.Stdout, os.Stderr
	slirp.SysProcAttr = &syscall.SysProcAttr{Chroot: engineRoot, Pdeathsig: syscall.SIGKILL}
	if err := slirp.Start(); err != nil {
		return fmt.Errorf("cannot start the network: %w", err)
	}

	failed := make(chan error, 3)
	go func() { failed <- fmt.Errorf("the engine's system ended (%v)", system.Wait()) }()
	go func() { failed <- fmt.Errorf("the engine's network ended (%v)", slirp.Wait()) }()
	go func() {
		failed <- runForwarder(system.Process.Pid, cfg, filepath.Join(dir, "native.json"), portsFile, dnsFile)
	}()
	stop := make(chan os.Signal, 1)
	signal.Notify(stop, syscall.SIGTERM, syscall.SIGINT, syscall.SIGHUP)
	ended := make(chan string, 1)
	if cfg.StopWithStdin {
		h := newHolders()
		h.add(os.Stdin, func() {})
		if l, err := listenForApp(dir, h); err != nil {
			log.Printf("a restarted app can't take hold of the engine: %v", err)
		} else {
			defer l.Close()
		}
		owner := appOf(dir)
		go func() { ended <- h.follow(func(pid string) error { return owner.bringBack(h, pid) }) }()
	}
	select {
	case err := <-failed:
		return err
	case <-stop:
		log.Print("stopping")
	case why := <-ended:
		log.Printf("stopping: %s", why)
	}
	syscall.Kill(system.Process.Pid, syscall.SIGTERM)
	select {
	case <-failed:
	case <-time.After(35 * time.Second):
		log.Print("the engine took too long to stop")
	}
	return nil
}

func loopPath(n int) (string, error) {
	for _, p := range []string{"/dev/block/loop", "/dev/loop"} {
		if _, err := os.Stat(p + strconv.Itoa(n)); err == nil {
			return p + strconv.Itoa(n), nil
		}
	}
	return "", errors.New("the loop device did not appear")
}

// attachLoop makes a file usable as a disk. The kernel lets go of it when nothing uses it any more.
func attachLoop(path string, readOnly bool) (*os.File, error) {
	mode, flags := os.O_RDWR, uint32(unix.LO_FLAGS_AUTOCLEAR)
	if readOnly {
		mode, flags = os.O_RDONLY, flags|unix.LO_FLAGS_READ_ONLY
	}
	f, err := os.OpenFile(path, mode, 0)
	if err != nil {
		return nil, err
	}
	defer f.Close()
	ctl, err := os.OpenFile("/dev/loop-control", os.O_RDWR, 0)
	if err != nil {
		return nil, err
	}
	defer ctl.Close()
	for range 20 {
		n, err := unix.IoctlRetInt(int(ctl.Fd()), unix.LOOP_CTL_GET_FREE)
		if err != nil {
			return nil, err
		}
		var dev string
		for range 20 {
			if dev, err = loopPath(n); err == nil {
				break
			}
			time.Sleep(100 * time.Millisecond)
		}
		if err != nil {
			return nil, err
		}
		l, err := os.OpenFile(dev, mode, 0)
		if err != nil {
			return nil, err
		}
		cfg := unix.LoopConfig{Fd: uint32(f.Fd()), Size: 4096}
		cfg.Info.Flags = flags
		err = unix.IoctlLoopConfigure(int(l.Fd()), &cfg)
		if err == nil {
			return l, nil
		}
		l.Close()
		// Android uses loop devices too, so another program may have taken this one.
		if !errors.Is(err, unix.EBUSY) {
			return nil, err
		}
	}
	return nil, errors.New("no free loop device")
}

// makeDev gives the engine a device folder with only harmless devices. The phone's own
// partitions are left out, so not even a privileged container is handed them.
func makeDev(dir string, data *os.File) error {
	if err := unix.Mount("dev", dir, "tmpfs", unix.MS_NOSUID, "mode=755"); err != nil {
		return err
	}
	node := func(name string, mode uint32, major, minor uint32) error {
		p := filepath.Join(dir, name)
		os.MkdirAll(filepath.Dir(p), 0o755)
		if err := unix.Mknod(p, mode, int(unix.Mkdev(major, minor))); err != nil {
			return fmt.Errorf("device %s: %w", name, err)
		}
		return os.Chmod(p, os.FileMode(mode&0o777))
	}
	for name, d := range map[string][2]uint32{"null": {1, 3}, "zero": {1, 5}, "full": {1, 7}, "random": {1, 8}, "urandom": {1, 9}, "tty": {5, 0}, "net/tun": {10, 200}, "fuse": {10, 229}} {
		if err := node(name, unix.S_IFCHR|0o666, d[0], d[1]); err != nil {
			return err
		}
	}
	var st unix.Stat_t
	if err := unix.Fstat(int(data.Fd()), &st); err != nil {
		return err
	}
	if err := node("mxd-data", unix.S_IFBLK|0o600, unix.Major(uint64(st.Rdev)), unix.Minor(uint64(st.Rdev))); err != nil {
		return err
	}
	for name, to := range map[string]string{"ptmx": "pts/ptmx", "fd": "/proc/self/fd", "stdin": "/proc/self/fd/0", "stdout": "/proc/self/fd/1", "stderr": "/proc/self/fd/2"} {
		os.Symlink(to, filepath.Join(dir, name))
	}
	for _, d := range []string{"pts", "shm"} {
		os.MkdirAll(filepath.Join(dir, d), 0o755)
	}
	return nil
}

// enterSystem makes the engine's system the only thing its processes can see, then starts it.
// The phone's own files are no longer reachable from there, not even for a privileged container.
func enterSystem(root string) error {
	if err := unix.PivotRoot(root, root+"/lower"); err != nil {
		return fmt.Errorf("cannot enter the engine's system: %w", err)
	}
	if err := unix.Chdir("/"); err != nil {
		return err
	}
	if err := unix.Unmount("/lower", unix.MNT_DETACH); err != nil {
		return err
	}
	os.Unsetenv("MXD_STAGE")
	return syscall.Exec("/bin/sh", []string{"sh", "/usr/lib/mxd/init"}, os.Environ())
}
