package main

import (
	"encoding/binary"
	"encoding/json"
	"errors"
	"fmt"
	"log"
	"net"
	"os"
	"path/filepath"
	"runtime"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"
	"unsafe"

	"golang.org/x/sys/unix"
)

// Android filters the traffic of every user number from 10000 up, because those are apps to it.
// The filter sits on the top control group, so it also hits containers, and it silently drops
// what belongs to numbers it doesn't know, such as 65532 in many images. It goes by the user who
// made the socket. So for those users this helper makes the socket and accepts the connections,
// as root, and hands them over. Nothing on the phone changes.
//
// It works through seccomp notifications: the kernel stops the container's socket and accept
// calls and asks here. runc sends us the line to the kernel for every process it starts.
//
// The same line answers a second question. Images with s6-overlay, such as linuxserver.io's, refuse
// to start unless they are process 1, which needs a process list of their own. When the main process
// of such a container asks for its number, it is told 1.
//
// And it judges signals. Without process lists of their own, a container's root could end programs
// of other containers and of the phone. So a signal only passes to processes of the same container.

const (
	usersSock    = "/run/mxd/users.sock"
	usersFlag    = "/run/mxd/filters-users" // init makes this when Android's filter is there
	firstAppUser = 10000

	notifRecv  = 0xC0502100
	notifSend  = 0xC0182101
	notifValid = 0x40082102
	notifAddFD = 0x40182103
	notifFlags = 0x40082104 // since Linux 6.6

	respContinue = 1 // let the kernel do the call as if we were not there
	addFDSend    = 2 // add the file and answer the call in one step
)

type notif struct {
	id         uint64
	pid, flags uint32
	nr         int32
	arch       uint32
	ip         uint64
	args       [6]uint64
}
type notifResp struct {
	id    uint64
	val   int64
	err   int32
	flags uint32
}
type notifAdd struct {
	id                              uint64
	flags, srcFD, newFD, newFDFlags uint32
}

func ioctl(fd int, req uintptr, p unsafe.Pointer) error {
	if _, _, e := unix.Syscall(unix.SYS_IOCTL, uintptr(fd), req, uintptr(p)); e != 0 {
		return e
	}
	return nil
}

// Calls by architecture: 64-bit ARM, and 32-bit ARM programs on the same kernel.
var callNames = map[uint32]map[int32]string{
	unix.AUDIT_ARCH_AARCH64: {198: "socket", 202: "accept", 242: "accept4", 172: "getpid",
		129: "signal", 130: "signal", 138: "signal", 434: "signal"},
	unix.AUDIT_ARCH_ARM: {281: "socket", 285: "accept", 366: "accept4", 20: "getpid",
		37: "signal", 238: "signal", 178: "signal", 434: "signal"},
}

func usersMain() error {
	os.Remove(usersSock)
	l, err := net.ListenUnix("unix", &net.UnixAddr{Name: usersSock, Net: "unix"})
	if err != nil {
		return err
	}
	os.Chmod(usersSock, 0o600)
	for {
		c, err := l.AcceptUnix()
		if err != nil {
			return err
		}
		fds, first, err := receiveFDs(c)
		c.Close()
		if err != nil {
			log.Printf("container users: %v", err)
			continue
		}
		for _, fd := range fds {
			go (&userHelper{fd: fd, first: first}).serve()
		}
	}
}

// receiveFDs also returns the number of the container's main process, which runc sends along.
func receiveFDs(c *net.UnixConn) ([]int, int, error) {
	c.SetDeadline(time.Now().Add(10 * time.Second))
	b, oob := make([]byte, 1<<20), make([]byte, unix.CmsgSpace(16*4))
	size, n, _, _, err := c.ReadMsgUnix(b, oob)
	if err != nil {
		return nil, 0, err
	}
	msgs, err := unix.ParseSocketControlMessage(oob[:n])
	if err != nil {
		return nil, 0, err
	}
	var all []int
	for _, m := range msgs {
		if fds, err := unix.ParseUnixRights(&m); err == nil {
			all = append(all, fds...)
		}
	}
	for _, fd := range all {
		unix.CloseOnExec(fd)
	}
	return all, mainProcess(b[:size]), nil
}

func mainProcess(state []byte) int {
	var s struct{ State struct{ Pid int } }
	json.Unmarshal(state, &s)
	return s.State.Pid
}

type userHelper struct {
	fd    int
	first int    // the container's main process
	group string // its control group
	once  sync.Once
	make  chan makeSocket // to the thread that lives in the container's network
	net   string          // which network that is

	mu      sync.Mutex
	waiting map[uint64][]accepted // connections whose caller was interrupted, by listening socket
}
type makeSocket struct {
	domain, typ, proto int
	done               chan socketResult
}
type socketResult struct {
	fd  int
	err error
}
type accepted struct {
	fd   int
	addr unix.Sockaddr
}

func (h *userHelper) serve() {
	defer unix.Close(h.fd)
	defer func() {
		if h.make != nil {
			close(h.make)
		}
		for _, l := range h.waiting {
			for _, a := range l {
				unix.Close(a.fd)
			}
		}
	}()
	// Hand the processor straight over between the program and us. Only makes it faster.
	h.group = controlGroup(h.first)
	quick := uint64(1)
	ioctl(h.fd, notifFlags, unsafe.Pointer(&quick))
	var busy sync.WaitGroup
	defer busy.Wait()
	for {
		p := []unix.PollFd{{Fd: int32(h.fd), Events: unix.POLLIN}}
		if _, err := unix.Poll(p, -1); err != nil {
			if err == unix.EINTR {
				continue
			}
			return
		}
		if p[0].Revents&unix.POLLIN == 0 {
			return // no process uses the filter any more
		}
		var n notif
		if err := ioctl(h.fd, notifRecv, unsafe.Pointer(&n)); err != nil {
			continue // the caller was interrupted or ended
		}
		if callNames[n.arch][n.nr] == "signal" {
			if err := h.judgeSignal(int(int32(n.args[0]))); err != nil {
				h.refuse(n, err)
			} else {
				h.pass(n)
			}
			continue
		}
		// Most containers run as root or a low user. They are answered right here.
		user, process, err := callerOf(n.pid)
		if err == nil && callNames[n.arch][n.nr] == "getpid" {
			if process == h.first {
				ioctl(h.fd, notifSend, unsafe.Pointer(&notifResp{id: n.id, val: 1}))
			} else {
				h.pass(n)
			}
			continue
		}
		if err != nil || user < firstAppUser {
			h.pass(n)
			continue
		}
		busy.Add(1)
		go func() {
			defer busy.Done()
			h.handle(n, process)
		}()
	}
}

// signalCalls take a process number first: kill, tkill, rt_sigqueueinfo and pidfd_open. tgkill is
// left out, because Go and Java programs use it on themselves all the time.
var signalCalls = []any{"kill", "tkill", "rt_sigqueueinfo", "pidfd_open"}

func controlGroup(pid int) string {
	b, _ := os.ReadFile(fmt.Sprintf("/proc/%d/cgroup", pid))
	for l := range strings.Lines(string(b)) {
		if g, ok := strings.CutPrefix(l, "0::"); ok {
			return strings.TrimSpace(g)
		}
	}
	return ""
}

func inGroup(group, parent string) bool {
	return len(parent) > 1 && (group == parent || strings.HasPrefix(group, parent+"/"))
}

// judgeSignal answers as if the container had its own process list: what isn't in it doesn't exist.
func (h *userHelper) judgeSignal(target int) error {
	switch {
	case target == 0: // the caller's own process group
		return nil
	case target == -1:
		return unix.EPERM
	case target > 0:
		if inGroup(controlGroup(target), h.group) {
			return nil
		}
		return unix.ESRCH
	}
	// A process group never spans containers, so one member is enough.
	found := unix.ESRCH
	filepath.WalkDir("/sys/fs/cgroup"+h.group, func(path string, d os.DirEntry, err error) error {
		if err != nil || !d.IsDir() || len(h.group) < 2 {
			return nil
		}
		b, _ := os.ReadFile(path + "/cgroup.procs")
		for f := range strings.FieldsSeq(string(b)) {
			pid, _ := strconv.Atoi(f)
			if g, err := unix.Getpgid(pid); err == nil && g == -target {
				found = 0
				return filepath.SkipAll
			}
		}
		return nil
	})
	if found == 0 {
		return nil
	}
	return found
}

func (h *userHelper) pass(n notif) {
	ioctl(h.fd, notifSend, unsafe.Pointer(&notifResp{id: n.id, flags: respContinue}))
}

func (h *userHelper) refuse(n notif, err error) {
	var e unix.Errno
	if !errors.As(err, &e) {
		e = unix.EIO
	}
	ioctl(h.fd, notifSend, unsafe.Pointer(&notifResp{id: n.id, err: -int32(e)}))
}

func (h *userHelper) valid(n notif) bool {
	return ioctl(h.fd, notifValid, unsafe.Pointer(&n.id)) == nil
}

// give puts our file into the calling program and makes it the call's answer.
func (h *userHelper) give(n notif, fd int, cloexec bool) error {
	a := notifAdd{id: n.id, flags: addFDSend, srcFD: uint32(fd)}
	if cloexec {
		a.newFDFlags = unix.O_CLOEXEC
	}
	// No signal may arrive here, and Go sends itself many. If this call is interrupted before the
	// file is added, the kernel still answers the program, with file number 0.
	runtime.LockOSThread()
	defer runtime.UnlockOSThread()
	var all, before unix.Sigset_t
	for i := range all.Val {
		all.Val[i] = ^all.Val[i]
	}
	if err := unix.PthreadSigmask(unix.SIG_BLOCK, &all, &before); err != nil {
		return err
	}
	defer unix.PthreadSigmask(unix.SIG_SETMASK, &before, nil)
	return ioctl(h.fd, notifAddFD, unsafe.Pointer(&a))
}

// callerOf reads who makes the call: the user its files and sockets get, and its process.
func callerOf(pid uint32) (user, process int, err error) {
	b, err := os.ReadFile(fmt.Sprintf("/proc/%d/status", pid))
	if err != nil {
		return 0, 0, err
	}
	return parseStatus(string(b))
}

func parseStatus(s string) (user, process int, err error) {
	user, process = -1, -1
	for l := range strings.Lines(s) {
		f := strings.Fields(l)
		switch {
		case len(f) == 5 && f[0] == "Uid:":
			user, _ = strconv.Atoi(f[4])
		case len(f) == 2 && f[0] == "Tgid:":
			process, _ = strconv.Atoi(f[1])
		}
	}
	if user < 0 || process < 0 {
		return 0, 0, errors.New("unreadable process status")
	}
	return user, process, nil
}

func (h *userHelper) handle(n notif, process int) {
	switch callNames[n.arch][n.nr] {
	case "socket":
		h.socket(n)
	case "accept":
		h.accept(n, process, 0)
	case "accept4":
		h.accept(n, process, int(int32(n.args[3])))
	default:
		h.pass(n)
	}
}

func (h *userHelper) socket(n notif) {
	domain, typ, proto := int(int32(n.args[0])), int(int32(n.args[1])), int(int32(n.args[2]))
	kind := typ &^ (unix.SOCK_CLOEXEC | unix.SOCK_NONBLOCK)
	// Only what any user may have. Raw sockets need a permission, which the kernel should judge.
	ordinary := (kind == unix.SOCK_STREAM && (proto == 0 || proto == unix.IPPROTO_TCP)) ||
		(kind == unix.SOCK_DGRAM && (proto == 0 || proto == unix.IPPROTO_UDP))
	if !ordinary || (domain != unix.AF_INET && domain != unix.AF_INET6) {
		h.pass(n)
		return
	}
	network := fmt.Sprintf("/proc/%d/ns/net", n.pid)
	h.once.Do(func() {
		h.make = make(chan makeSocket)
		started := make(chan error)
		go h.liveIn(network, started)
		if err := <-started; err != nil {
			log.Printf("container users: cannot enter the network: %v", err)
			return
		}
		h.net, _ = os.Readlink(network)
	})
	// A program may have moved to a network of its own, as Docker in Docker does.
	if now, err := os.Readlink(network); err != nil || h.net == "" || now != h.net {
		h.pass(n)
		return
	}
	m := makeSocket{domain, typ | unix.SOCK_CLOEXEC, proto, make(chan socketResult, 1)}
	h.make <- m
	r := <-m.done
	if r.err != nil {
		h.refuse(n, r.err)
		return
	}
	defer unix.Close(r.fd)
	if h.give(n, r.fd, typ&unix.SOCK_CLOEXEC != 0) != nil && h.valid(n) {
		h.pass(n)
	}
}

// liveIn makes sockets in the container's network. Its thread never goes back to Go.
func (h *userHelper) liveIn(network string, started chan<- error) {
	runtime.LockOSThread()
	ns, err := unix.Open(network, unix.O_RDONLY|unix.O_CLOEXEC, 0)
	if err == nil {
		err = unix.Setns(ns, unix.CLONE_NEWNET)
		unix.Close(ns)
	}
	started <- err
	if err != nil {
		return
	}
	for m := range h.make {
		fd, err := unix.Socket(m.domain, m.typ, m.proto)
		m.done <- socketResult{fd, err}
	}
}

func (h *userHelper) accept(n notif, process, flags int) {
	pidfd, err := unix.PidfdOpen(process, 0)
	if err != nil {
		h.pass(n)
		return
	}
	defer unix.Close(pidfd)
	l, err := unix.PidfdGetfd(pidfd, int(int32(n.args[0])), 0)
	if err != nil {
		h.pass(n)
		return
	}
	defer unix.Close(l)
	domain, err := unix.GetsockoptInt(l, unix.SOL_SOCKET, unix.SO_DOMAIN)
	listening, _ := unix.GetsockoptInt(l, unix.SOL_SOCKET, unix.SO_ACCEPTCONN)
	if err != nil || listening == 0 || (domain != unix.AF_INET && domain != unix.AF_INET6) || !h.valid(n) {
		h.pass(n)
		return
	}
	var st unix.Stat_t
	unix.Fstat(l, &st)
	status, _ := unix.FcntlInt(uintptr(l), unix.F_GETFL, 0)
	var deadline time.Time
	if tv, err := unix.GetsockoptTimeval(l, unix.SOL_SOCKET, unix.SO_RCVTIMEO); err == nil && tv.Nano() > 0 {
		deadline = time.Now().Add(time.Duration(tv.Nano()))
	}
	c, err := h.next(n, l, st.Ino, status&unix.O_NONBLOCK != 0, deadline)
	if err == errGone {
		return
	}
	if err != nil {
		h.refuse(n, err)
		return
	}
	if flags&unix.SOCK_NONBLOCK != 0 {
		unix.SetNonblock(c.fd, true)
	}
	writePeer(int(n.pid), n.args[1], n.args[2], c.addr)
	if h.give(n, c.fd, flags&unix.SOCK_CLOEXEC != 0) != nil {
		// A signal came in between. The program asks again and gets this connection then.
		h.mu.Lock()
		if h.waiting == nil {
			h.waiting = map[uint64][]accepted{}
		}
		h.waiting[st.Ino] = append(h.waiting[st.Ino], c)
		h.mu.Unlock()
		return
	}
	unix.Close(c.fd)
}

var errGone = errors.New("the caller is gone")

func (h *userHelper) next(n notif, l int, socket uint64, nonblock bool, deadline time.Time) (accepted, error) {
	for {
		h.mu.Lock()
		if w := h.waiting[socket]; len(w) > 0 {
			h.waiting[socket] = w[1:]
			h.mu.Unlock()
			return w[0], nil
		}
		h.mu.Unlock()
		p := []unix.PollFd{{Fd: int32(l), Events: unix.POLLIN}}
		wait := 300
		if nonblock {
			wait = 0
		}
		ready, err := unix.Poll(p, wait)
		if err != nil && err != unix.EINTR {
			return accepted{}, err
		}
		if !h.valid(n) {
			return accepted{}, errGone
		}
		if ready > 0 {
			// Another process may take the connection first, so this must not wait. The "don't
			// wait" setting belongs to the socket and is shared with the program, so it is left
			// alone: with poll just done, the chance of waiting is tiny and only delays this call.
			fd, addr, err := unix.Accept4(l, unix.SOCK_CLOEXEC)
			if err == nil {
				return accepted{fd, addr}, nil
			}
			if err != unix.EINTR && (err != unix.EAGAIN || nonblock) {
				return accepted{}, err
			}
		} else if nonblock {
			return accepted{}, unix.EAGAIN
		}
		if !deadline.IsZero() && time.Now().After(deadline) {
			return accepted{}, unix.EAGAIN
		}
	}
}

// peerBytes is the address as the kernel writes it.
func peerBytes(a unix.Sockaddr) []byte {
	switch a := a.(type) {
	case *unix.SockaddrInet4:
		b := make([]byte, 16)
		binary.LittleEndian.PutUint16(b, unix.AF_INET)
		binary.BigEndian.PutUint16(b[2:], uint16(a.Port))
		copy(b[4:], a.Addr[:])
		return b
	case *unix.SockaddrInet6:
		b := make([]byte, 28)
		binary.LittleEndian.PutUint16(b, unix.AF_INET6)
		binary.BigEndian.PutUint16(b[2:], uint16(a.Port))
		copy(b[8:], a.Addr[:])
		binary.LittleEndian.PutUint32(b[24:], a.ZoneId)
		return b
	}
	return nil
}

func writePeer(pid int, addr, length uint64, from unix.Sockaddr) {
	if addr == 0 || length == 0 {
		return
	}
	mem := func(write bool, at uint64, b []byte) bool {
		if len(b) == 0 {
			return true
		}
		local := []unix.Iovec{{Base: &b[0]}}
		local[0].SetLen(len(b))
		remote := []unix.RemoteIovec{{Base: uintptr(at), Len: len(b)}}
		var n int
		var err error
		if write {
			n, err = unix.ProcessVMWritev(pid, local, remote, 0)
		} else {
			n, err = unix.ProcessVMReadv(pid, local, remote, 0)
		}
		return err == nil && n == len(b)
	}
	room := make([]byte, 4)
	if !mem(false, length, room) {
		return
	}
	b := peerBytes(from)
	full := len(b)
	b = b[:min(full, int(binary.LittleEndian.Uint32(room)))]
	mem(true, addr, b)
	binary.LittleEndian.PutUint32(room, uint32(full))
	mem(true, length, room)
}

// androidFiltersUsers tells if this phone has Android's traffic filter.
func androidFiltersUsers() bool {
	m, _ := filepath.Glob("/sys/fs/bpf/netd_shared/prog_netd_*egress*")
	return len(m) > 0
}

// ---- The container's side: which calls the kernel asks us about ----

// Address families the kernel knows. The filter needs them one by one.
const families = 46

func argMatches(a map[string]any, v uint64) bool {
	num := func(k string) uint64 { n, _ := strconv.ParseUint(fmt.Sprint(a[k]), 10, 64); return n }
	want := num("value")
	switch a["op"] {
	case "SCMP_CMP_EQ":
		return v == want
	case "SCMP_CMP_NE":
		return v != want
	case "SCMP_CMP_LT":
		return v < want
	case "SCMP_CMP_LE":
		return v <= want
	case "SCMP_CMP_GT":
		return v > want
	case "SCMP_CMP_GE":
		return v >= want
	case "SCMP_CMP_MASKED_EQ":
		return v&want == num("valueTwo")
	}
	return false
}

// allowsFamily follows runc: conditions on different arguments must all hold, but when one
// argument has several conditions, any of them is enough.
func allowsFamily(args []any, family uint64) bool {
	if len(args) == 0 {
		return true
	}
	met := 0
	for _, a := range args {
		if argMatches(obj(a), family) {
			met++
		}
	}
	return met == len(args) || (len(args) > 1 && met > 0)
}

// askAboutSockets changes a filter that allows sockets so that the kernel asks the helper about
// internet sockets. What the filter refuses stays refused.
func askAboutSockets(s map[string]any) {
	names := []any{"socket", "accept", "accept4"}
	if s["defaultAction"] == "SCMP_ACT_ALLOW" {
		s["syscalls"] = append(list(s["syscalls"]), notifyRules(true, true)...)
		s["listenerPath"] = usersSock
		return
	}
	var rules []any
	internet, accept := false, false
	var other []any
	for _, r := range list(s["syscalls"]) {
		m := obj(r)
		var kept []any
		socket, plain := false, false
		for _, n := range list(m["names"]) {
			switch n {
			case names[0]:
				socket = true
			case names[1], names[2]:
				plain = true
			default:
				kept = append(kept, n)
			}
		}
		if m["action"] == "SCMP_ACT_ALLOW" {
			accept = accept || plain
			if socket {
				for f := range uint64(families) {
					onlyFamily := true
					for _, a := range list(m["args"]) {
						onlyFamily = onlyFamily && fmt.Sprint(obj(a)["index"]) == "0"
					}
					if !onlyFamily || !allowsFamily(list(m["args"]), f) {
						continue
					}
					if f == unix.AF_INET || f == unix.AF_INET6 {
						internet = true
					} else {
						other = append(other, f)
					}
				}
			}
		}
		if len(kept) > 0 {
			m["names"] = kept
			rules = append(rules, m)
		}
	}
	done := map[any]bool{}
	for _, f := range other {
		if !done[f] {
			done[f] = true
			rules = append(rules, familyRule(f, "SCMP_ACT_ALLOW"))
		}
	}
	s["syscalls"] = append(rules, notifyRules(internet, accept)...)
	s["listenerPath"] = usersSock
}

// sayProcess1 makes the kernel ask the helper about getpid. Every filter allows that call.
func sayProcess1(s map[string]any) { askAbout(s, []any{"getpid"}) }

// askAboutSignals replaces the rules for these calls. The helper also refuses kill(-1).
func askAboutSignals(s map[string]any) { askAbout(s, signalCalls) }

func askAbout(s map[string]any, calls []any) {
	allowed := map[any]bool{}
	var rules []any
	for _, r := range list(s["syscalls"]) {
		m := obj(r)
		m["names"] = slices.DeleteFunc(list(m["names"]), func(n any) bool {
			if !slices.Contains(calls, n) {
				return false
			}
			allowed[n] = allowed[n] || m["action"] == "SCMP_ACT_ALLOW"
			return true
		})
		if len(list(m["names"])) > 0 {
			rules = append(rules, m)
		}
	}
	ask := slices.DeleteFunc(slices.Clone(calls), func(n any) bool { return !allowed[n] && s["defaultAction"] != "SCMP_ACT_ALLOW" })
	if len(ask) > 0 {
		rules = append(rules, map[string]any{"names": ask, "action": "SCMP_ACT_NOTIFY"})
		s["listenerPath"] = usersSock
	}
	s["syscalls"] = rules
}

// wantsProcess1 recognises s6-overlay, versions 1 to 3. systemd is left out on purpose: when it
// shuts down it ends every process it can see, and a privileged container sees the phone's.
func wantsProcess1(root string) bool {
	for _, p := range []string{"package/admin/s6-overlay*", "etc/s6-overlay", "etc/s6/init"} {
		if m, _ := filepath.Glob(filepath.Join(root, p)); len(m) > 0 {
			return true
		}
	}
	return false
}

func familyRule(f any, action string) map[string]any {
	return map[string]any{"names": []any{"socket"}, "action": action,
		"args": []any{map[string]any{"index": 0, "value": f, "op": "SCMP_CMP_EQ"}}}
}

func notifyRules(internet, accept bool) (rules []any) {
	if internet {
		rules = append(rules, familyRule(unix.AF_INET, "SCMP_ACT_NOTIFY"), familyRule(unix.AF_INET6, "SCMP_ACT_NOTIFY"))
	}
	if accept {
		rules = append(rules, map[string]any{"names": []any{"accept", "accept4"}, "action": "SCMP_ACT_NOTIFY"})
	}
	return rules
}
