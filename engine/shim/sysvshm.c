/*
 * System V shared memory for kernels built without it, backed by files in /dev/shm.
 * Loaded into containers with LD_PRELOAD. Uses no libc, so it works with glibc and musl alike.
 * Covers what PostgreSQL and similar programs do: shmget, shmat, shmdt, shmctl.
 */
typedef unsigned long ul;
typedef long time_long;

#define AT_FDCWD -100
#define O_RDWR 2
#define O_CREAT 0100
#define O_EXCL 0200
#define O_CLOEXEC 02000000
#define IPC_CREAT 01000
#define IPC_EXCL 02000
#define IPC_RMID 0
#define IPC_SET 1
#define IPC_STAT 2
#define SHM_RDONLY 010000
#define SHM_REMAP 040000
#define ENOENT 2
#define ENOMEM 12
#define EEXIST 17
#define EINVAL 22
#define MAX_ATTACH 256

extern int *__errno_location(void);

static long sys(long n, long a, long b, long c, long d, long e, long f) {
    register long x8 __asm__("x8") = n, x0 __asm__("x0") = a, x1 __asm__("x1") = b, x2 __asm__("x2") = c,
        x3 __asm__("x3") = d, x4 __asm__("x4") = e, x5 __asm__("x5") = f;
    __asm__ volatile("svc 0" : "+r"(x0) : "r"(x8), "r"(x1), "r"(x2), "r"(x3), "r"(x4), "r"(x5) : "memory", "cc");
    return x0;
}
#define NR_openat 56
#define NR_close 57
#define NR_unlinkat 35
#define NR_ftruncate 46
#define NR_fstat 80
#define NR_mmap 222
#define NR_munmap 215
#define NR_getrandom 278

static long fail(long e) { *__errno_location() = (int)-e; return -1; }

/* An id is the key for keyed segments. Private ones get a random id with the top bit clear. */
static char *name(char *b, unsigned id) {
    const char *p = "/dev/shm/.sysv-";
    char *o = b;
    while (*p) *o++ = *p++;
    for (int i = 28; i >= 0; i -= 4) *o++ = "0123456789abcdef"[(id >> i) & 15];
    *o = 0;
    return b;
}
static long opn(unsigned id, int flags, int mode) {
    char b[32];
    return sys(NR_openat, AT_FDCWD, (long)name(b, id), flags | O_CLOEXEC, mode, 0, 0);
}

struct kstat { ul dev, ino; unsigned mode, nlink, uid, gid; ul rdev, pad; long size; int blksize, pad2; long blocks, at, atn, mt, mtn, ct, ctn; unsigned u[2]; };

static struct { void *addr; ul size; } attached[MAX_ATTACH];

__attribute__((visibility("default"))) int shmget(int key, ul size, int flg) {
    unsigned id = (unsigned)key;
    int private = key == 0;
    if (private) {
        sys(NR_getrandom, (long)&id, 4, 0, 0, 0, 0);
        flg |= IPC_CREAT | IPC_EXCL;
    }
    id &= 0x7fffffff;
    long fd = opn(id, O_RDWR | ((flg & IPC_CREAT) ? O_CREAT | O_EXCL : 0), flg & 0777);
    if (fd == -EEXIST && !(flg & IPC_EXCL)) fd = opn(id, O_RDWR, 0);
    else if (fd >= 0 && (flg & IPC_CREAT)) {
        long r = sys(NR_ftruncate, fd, (long)size, 0, 0, 0, 0);
        sys(NR_close, fd, 0, 0, 0, 0, 0);
        return r < 0 ? (int)fail(r) : (int)id;
    }
    if (fd < 0) return (int)fail(fd);
    struct kstat st;
    long r = sys(NR_fstat, fd, (long)&st, 0, 0, 0, 0);
    sys(NR_close, fd, 0, 0, 0, 0, 0);
    if (r < 0) return (int)fail(r);
    if ((ul)st.size < size) return (int)fail(-EINVAL);
    return (int)id;
}

__attribute__((visibility("default"))) void *shmat(int id, const void *addr, int flg) {
    long fd = opn((unsigned)id, (flg & SHM_RDONLY) ? 0 : O_RDWR, 0);
    if (fd < 0) return (void *)fail(fd == -ENOENT ? -EINVAL : fd);
    struct kstat st;
    long r = sys(NR_fstat, fd, (long)&st, 0, 0, 0, 0);
    ul len = (ul)st.size;
    if (r >= 0) r = sys(NR_mmap, (long)addr, (long)len, (flg & SHM_RDONLY) ? 1 : 3, 1 | (addr ? ((flg & SHM_REMAP) ? 0x10 : 0x100000) : 0), fd, 0);
    sys(NR_close, fd, 0, 0, 0, 0, 0);
    if (r < 0 && r > -4096) return (void *)fail(r);
    for (int i = 0; i < MAX_ATTACH; i++) {
        void *none = 0;
        if (__atomic_compare_exchange_n(&attached[i].addr, &none, (void *)r, 0, __ATOMIC_ACQ_REL, __ATOMIC_ACQUIRE)) {
            attached[i].size = len;
            return (void *)r;
        }
    }
    sys(NR_munmap, r, (long)len, 0, 0, 0, 0);
    return (void *)fail(-ENOMEM);
}

__attribute__((visibility("default"))) int shmdt(const void *addr) {
    for (int i = 0; i < MAX_ATTACH; i++)
        if (addr && attached[i].addr == addr) {
            long r = sys(NR_munmap, (long)addr, (long)attached[i].size, 0, 0, 0, 0);
            __atomic_store_n(&attached[i].addr, (void *)0, __ATOMIC_RELEASE);
            return r < 0 ? (int)fail(r) : 0;
        }
    return (int)fail(-EINVAL);
}

struct shmds { int key; unsigned uid, gid, cuid, cgid, mode; unsigned short seq, pad; ul u1, u2; ul segsz; long at, dt, ct; int cpid, lpid; ul nattch, u3, u4; };

__attribute__((visibility("default"))) int shmctl(int id, int cmd, void *buf) {
    char b[32];
    cmd &= ~0x100;
    if (cmd == IPC_RMID) {
        long r = sys(NR_unlinkat, AT_FDCWD, (long)name(b, (unsigned)id), 0, 0, 0, 0);
        return r < 0 ? (int)fail(r == -ENOENT ? -EINVAL : r) : 0;
    }
    long fd = opn((unsigned)id, 0, 0);
    if (fd < 0) return (int)fail(fd == -ENOENT ? -EINVAL : fd);
    struct kstat st;
    long r = sys(NR_fstat, fd, (long)&st, 0, 0, 0, 0);
    sys(NR_close, fd, 0, 0, 0, 0, 0);
    if (r < 0) return (int)fail(r);
    if (cmd == IPC_SET) return 0;
    if (cmd != IPC_STAT) return (int)fail(-EINVAL);
    struct shmds *d = buf;
    for (ul i = 0; i < sizeof *d; i++) ((volatile char *)d)[i] = 0;
    d->key = id; d->uid = d->cuid = st.uid; d->gid = d->cgid = st.gid; d->mode = st.mode & 0777;
    d->segsz = (ul)st.size; d->ct = st.ct;
    /* Counts this process only. A fresh container has an empty /dev/shm, so nothing older can be attached. */
    for (int i = 0; i < MAX_ATTACH; i++) d->nattch += attached[i].addr != 0;
    return 0;
}
