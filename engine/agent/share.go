package main

import (
	"context"
	"errors"
	"fmt"
	"log"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"sync"
	"sync/atomic"
	"syscall"
	"time"

	"github.com/hanwen/go-fuse/v2/fs"
	"github.com/hanwen/go-fuse/v2/fuse"
	"golang.org/x/sys/unix"
)

// Shares one folder of the phone with containers, as /phone.
//
// Android's storage only lets root and Android's own users in, and refuses everybody else, such
// as user 999 of a database. So the engine can't simply mount the folder: this program stands in
// between and does the work as root. It goes through Android's storage and not to the disk below
// it, so other apps see every change and can open the files.
//
// The folder is mounted at a fixed place that only this program sees. The kernel keeps every
// access inside it and enforces "read only". Another choice replaces that mount while no
// request is under way, so it applies at once and nothing is ever half switched.

// PhoneFolder is what the owner picked in the app. An empty path means sharing is off.
type PhoneFolder struct {
	Path     string `json:"path"`
	ReadOnly bool   `json:"readOnly"`
}

var storagePath = regexp.MustCompile(`^/mnt/user/[0-9]+/(emulated/[0-9]+|[0-9A-F]{4}-[0-9A-F]{4})(/|$)`)

func (p PhoneFolder) check() error {
	if !storagePath.MatchString(p.Path) || filepath.Clean(p.Path) != p.Path {
		return errors.New("this is not a folder in the phone's storage")
	}
	return nil
}

const offNote = "No phone folder is shared.\nPick one in MXD Engine, on the Engine tab.\n"

type phoneShare struct {
	dir       string       // where the current folder is mounted, on the phone's side
	switching sync.RWMutex // held for reading by everything that uses a path below dir
	mounted   bool
	readOnly  atomic.Bool
	folder    atomic.Uint64 // counts changes of folder, so files left open can't reach the old one
	now       PhoneFolder
	source    unix.Stat_t
	lastErr   string
}

func startPhoneShare(dir, mountPoint string) (*phoneShare, error) {
	s := &phoneShare{dir: dir}
	for _, d := range []string{dir, dir + ".new", mountPoint} {
		if err := os.MkdirAll(d, 0o755); err != nil {
			return nil, err
		}
	}
	if err := s.off(); err != nil {
		return nil, err
	}
	root := &fs.LoopbackRoot{Path: dir}
	node := func() fs.InodeEmbedder { return &shareNode{LoopbackNode: fs.LoopbackNode{RootData: root}, s: s} }
	root.NewNode = func(*fs.LoopbackRoot, *fs.Inode, string, *syscall.Stat_t) fs.InodeEmbedder { return node() }
	root.RootNode = node()
	// Nothing is cached: other apps change these files too.
	_, err := fs.Mount(mountPoint, root.RootNode, &fs.Options{MountOptions: fuse.MountOptions{
		AllowOther: true, DirectMountStrict: true, DisableXAttrs: true, FsName: "phone", Name: "phone",
	}})
	return s, err
}

// put moves a prepared mount into place.
func (s *phoneShare) put(readOnly bool) error {
	flags := uintptr(unix.MS_REMOUNT | unix.MS_BIND | unix.MS_NOSUID | unix.MS_NODEV | unix.MS_NOEXEC)
	if readOnly {
		flags |= unix.MS_RDONLY
	}
	err := unix.Mount("", s.dir+".new", "", flags, "")
	if err == nil {
		// The old one has to go first: the kernel refuses to mount on a folder that was deleted.
		s.switching.Lock()
		if s.mounted {
			unix.Unmount(s.dir, unix.MNT_DETACH)
		}
		err = unix.Mount(s.dir+".new", s.dir, "", unix.MS_MOVE, "")
		s.mounted = err == nil
		s.switching.Unlock()
	}
	if err != nil {
		unix.Unmount(s.dir+".new", unix.MNT_DETACH)
	}
	return err
}

// using keeps the folder in place until the returned function is called.
func (s *phoneShare) using() func() {
	s.switching.RLock()
	return s.switching.RUnlock
}

func (s *phoneShare) off() error {
	s.readOnly.Store(true)
	s.folder.Add(1)
	s.now, s.source = PhoneFolder{}, unix.Stat_t{}
	if err := unix.Mount("phone-off", s.dir+".new", "tmpfs", 0, "mode=755,size=64k"); err != nil {
		return err
	}
	os.WriteFile(s.dir+".new/SHARING IS OFF.txt", []byte(offNote), 0o644)
	return s.put(true)
}

func (s *phoneShare) on(p PhoneFolder) error {
	if err := p.check(); err != nil {
		return err
	}
	// Without following links, so the folder really is the one that was picked.
	fd, err := unix.Openat2(unix.AT_FDCWD, p.Path, &unix.OpenHow{
		Flags: unix.O_PATH | unix.O_DIRECTORY | unix.O_CLOEXEC, Resolve: unix.RESOLVE_NO_SYMLINKS})
	if err != nil {
		return err
	}
	defer unix.Close(fd)
	var st unix.Stat_t
	if err := unix.Fstat(fd, &st); err != nil {
		return err
	}
	if err := unix.Mount(fmt.Sprintf("/proc/self/fd/%d", fd), s.dir+".new", "", unix.MS_BIND, ""); err != nil {
		return err
	}
	if p.Path != s.now.Path || p.ReadOnly {
		s.readOnly.Store(true) // the stricter setting first
	}
	if p.Path != s.now.Path || st.Ino != s.source.Ino || st.Dev != s.source.Dev {
		s.folder.Add(1)
	}
	if err := s.put(p.ReadOnly); err != nil {
		return err
	}
	s.readOnly.Store(p.ReadOnly)
	s.now, s.source = p, st
	return nil
}

// apply follows the owner's choice, and a folder that was deleted, made again or not there yet.
func (s *phoneShare) apply(want PhoneFolder) {
	if want.Path == "" {
		if s.now.Path != "" {
			if err := s.off(); err != nil {
				log.Printf("phone folder: cannot turn sharing off: %v", err)
				return
			}
			log.Print("phone folder: sharing is off")
		}
		s.lastErr = ""
		return
	}
	if s.now == want {
		var src, dst unix.Stat_t
		if unix.Stat(want.Path, &src) == nil && unix.Stat(s.dir, &dst) == nil && src.Ino == dst.Ino && src.Dev == dst.Dev {
			return
		}
	}
	if err := s.on(want); err != nil {
		if s.now.Path != "" {
			if err := s.off(); err != nil {
				log.Printf("phone folder: cannot turn sharing off: %v", err)
			}
		}
		if s.lastErr != err.Error() {
			s.lastErr = err.Error()
			log.Printf("phone folder: cannot share it yet: %v", err)
		}
		return
	}
	s.lastErr = ""
	log.Printf("phone folder: shared, read only: %v", want.ReadOnly)
}

func (s *phoneShare) follow(configFile string) {
	for ; ; time.Sleep(2 * time.Second) {
		if c, err := loadConfig(configFile); err == nil {
			s.apply(c.Phone)
		}
	}
}

// shareNode is a file or folder below /phone. Android's storage keeps no owners or permissions,
// so, as Docker Desktop does, every user is shown as the owner and may do what the share allows.
type shareNode struct {
	fs.LoopbackNode
	s *phoneShare
}

func present(ctx context.Context, a *fuse.Attr) {
	a.Mode = a.Mode&syscall.S_IFMT | 0o755
	if c, ok := fuse.FromContext(ctx); ok {
		a.Owner = c.Owner
	}
}

func (n *shareNode) entry(ctx context.Context, i *fs.Inode, out *fuse.EntryOut, e syscall.Errno) (*fs.Inode, syscall.Errno) {
	if e == 0 {
		present(ctx, &out.Attr)
	}
	return i, e
}

func (n *shareNode) Lookup(ctx context.Context, name string, out *fuse.EntryOut) (*fs.Inode, syscall.Errno) {
	defer n.s.using()()
	i, e := n.LoopbackNode.Lookup(ctx, name, out)
	return n.entry(ctx, i, out, e)
}

func (n *shareNode) Mkdir(ctx context.Context, name string, mode uint32, out *fuse.EntryOut) (*fs.Inode, syscall.Errno) {
	defer n.s.using()()
	i, e := n.LoopbackNode.Mkdir(ctx, name, mode, out)
	return n.entry(ctx, i, out, e)
}

func (n *shareNode) Create(ctx context.Context, name string, flags, mode uint32, out *fuse.EntryOut) (*fs.Inode, fs.FileHandle, uint32, syscall.Errno) {
	defer n.s.using()()
	gen := n.s.folder.Load()
	i, h, f, e := n.LoopbackNode.Create(ctx, name, flags|syscall.O_NOFOLLOW, mode, out)
	n.entry(ctx, i, out, e)
	if e != 0 {
		return nil, nil, 0, e
	}
	return i, &shareFile{h.(*fs.LoopbackFile), n.s, gen}, f, 0
}

func (n *shareNode) Open(ctx context.Context, flags uint32) (fs.FileHandle, uint32, syscall.Errno) {
	defer n.s.using()()
	gen := n.s.folder.Load()
	h, f, e := n.LoopbackNode.Open(ctx, flags)
	if e != 0 {
		return nil, 0, e
	}
	return &shareFile{h.(*fs.LoopbackFile), n.s, gen}, f, 0
}

func (n *shareNode) Getattr(ctx context.Context, h fs.FileHandle, out *fuse.AttrOut) syscall.Errno {
	defer n.s.using()()
	var e syscall.Errno
	if f, ok := h.(*shareFile); ok {
		if e = f.usable(); e == 0 {
			e = f.f.Getattr(ctx, out)
		}
	} else {
		e = n.LoopbackNode.Getattr(ctx, nil, out)
	}
	present(ctx, &out.Attr)
	return e
}

// Setattr accepts a change of owner or permissions without doing it, because tools like tar and
// pip treat a refusal as an error.
func (n *shareNode) Setattr(ctx context.Context, h fs.FileHandle, in *fuse.SetAttrIn, out *fuse.AttrOut) syscall.Errno {
	defer n.s.using()()
	if n.s.readOnly.Load() {
		return syscall.EROFS
	}
	in.Valid &^= fuse.FATTR_MODE | fuse.FATTR_UID | fuse.FATTR_GID
	var e syscall.Errno
	if f, ok := h.(*shareFile); ok {
		if e = f.usable(); e == 0 {
			e = n.LoopbackNode.Setattr(ctx, f.f, in, out)
		}
	} else {
		e = n.LoopbackNode.Setattr(ctx, nil, in, out)
	}
	present(ctx, &out.Attr)
	return e
}

func (n *shareNode) Access(ctx context.Context, mask uint32) syscall.Errno {
	if mask&unix.W_OK != 0 && n.s.readOnly.Load() {
		return syscall.EROFS
	}
	return 0
}

func (n *shareNode) Rmdir(ctx context.Context, name string) syscall.Errno {
	defer n.s.using()()
	return n.LoopbackNode.Rmdir(ctx, name)
}
func (n *shareNode) Unlink(ctx context.Context, name string) syscall.Errno {
	defer n.s.using()()
	return n.LoopbackNode.Unlink(ctx, name)
}
func (n *shareNode) Rename(ctx context.Context, name string, to fs.InodeEmbedder, newName string, flags uint32) syscall.Errno {
	defer n.s.using()()
	return n.LoopbackNode.Rename(ctx, name, to, newName, flags)
}
func (n *shareNode) Readlink(ctx context.Context) ([]byte, syscall.Errno) {
	defer n.s.using()()
	return n.LoopbackNode.Readlink(ctx)
}
func (n *shareNode) Statfs(ctx context.Context, out *fuse.StatfsOut) syscall.Errno {
	defer n.s.using()()
	return n.LoopbackNode.Statfs(ctx, out)
}
func (n *shareNode) OpendirHandle(ctx context.Context, flags uint32) (fs.FileHandle, uint32, syscall.Errno) {
	defer n.s.using()()
	return n.LoopbackNode.OpendirHandle(ctx, flags)
}
func (n *shareNode) Readdir(ctx context.Context) (fs.DirStream, syscall.Errno) {
	defer n.s.using()()
	return n.LoopbackNode.Readdir(ctx)
}

// Links and devices don't exist in Android's storage.
func (n *shareNode) Symlink(context.Context, string, string, *fuse.EntryOut) (*fs.Inode, syscall.Errno) {
	return nil, syscall.EPERM
}
func (n *shareNode) Link(context.Context, fs.InodeEmbedder, string, *fuse.EntryOut) (*fs.Inode, syscall.Errno) {
	return nil, syscall.EPERM
}
func (n *shareNode) Mknod(ctx context.Context, name string, mode, dev uint32, out *fuse.EntryOut) (*fs.Inode, syscall.Errno) {
	if mode&syscall.S_IFMT != syscall.S_IFREG {
		return nil, syscall.EPERM
	}
	defer n.s.using()()
	i, e := n.LoopbackNode.Mknod(ctx, name, mode, 0, out)
	return n.entry(ctx, i, out, e)
}

// The kernel falls back to ordinary calls for these.
func (n *shareNode) Tmpfile(context.Context, uint32, uint32, *fuse.EntryOut) (*fs.Inode, fs.FileHandle, uint32, syscall.Errno) {
	return nil, nil, 0, syscall.EOPNOTSUPP
}
func (n *shareNode) Statx(context.Context, fs.FileHandle, uint32, uint32, *fuse.StatxOut) syscall.Errno {
	return syscall.ENOSYS
}
func (n *shareNode) CopyFileRange(context.Context, fs.FileHandle, uint64, *fs.Inode, fs.FileHandle, uint64, uint64, uint64) (uint32, syscall.Errno) {
	return 0, syscall.ENOSYS
}

// shareFile is an open file. Each use checks that it still belongs to the shared folder. It must
// not offer PassthroughFd: the kernel would then skip these checks.
type shareFile struct {
	f   *fs.LoopbackFile
	s   *phoneShare
	gen uint64
}

func (f *shareFile) usable() syscall.Errno {
	if f.gen != f.s.folder.Load() {
		return syscall.ESTALE
	}
	return 0
}

func (f *shareFile) writable() syscall.Errno {
	if f.s.readOnly.Load() {
		return syscall.EROFS
	}
	return f.usable()
}

func (f *shareFile) Read(ctx context.Context, b []byte, off int64) (fuse.ReadResult, syscall.Errno) {
	if e := f.usable(); e != 0 {
		return nil, e
	}
	return f.f.Read(ctx, b, off)
}

func (f *shareFile) Write(ctx context.Context, b []byte, off int64) (uint32, syscall.Errno) {
	if e := f.writable(); e != 0 {
		return 0, e
	}
	return f.f.Write(ctx, b, off)
}

func (f *shareFile) Allocate(ctx context.Context, off, size uint64, mode uint32) syscall.Errno {
	if e := f.writable(); e != 0 {
		return e
	}
	return f.f.Allocate(ctx, off, size, mode)
}

func (f *shareFile) Lseek(ctx context.Context, off uint64, whence uint32) (uint64, syscall.Errno) {
	if e := f.usable(); e != 0 {
		return 0, e
	}
	return f.f.Lseek(ctx, off, whence)
}

func (f *shareFile) Flush(ctx context.Context) syscall.Errno            { return f.f.Flush(ctx) }
func (f *shareFile) Fsync(ctx context.Context, fl uint32) syscall.Errno { return f.f.Fsync(ctx, fl) }
func (f *shareFile) Release(ctx context.Context) syscall.Errno          { return f.f.Release(ctx) }

// phoneMount is where containers find the folder, seen from the phone's side.
func phoneMount(engineRoot string) string { return strings.TrimSuffix(engineRoot, "/") + "/phone" }
