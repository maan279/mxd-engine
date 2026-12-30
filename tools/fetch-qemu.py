#!/usr/bin/env python3
"""Collects QEMU for Android and only the libraries it needs, from Termux's packages.

Android only unpacks files named lib*.so from an APK, so "libz.so.1" becomes "libz_1.so".
Both spellings have the same length, so names are swapped in place in each file's string table.

Usage: fetch-qemu.py OUTPUT_DIR   (also writes qemu-packages.txt two folders up)
"""
import concurrent.futures, hashlib, io, pathlib, re, struct, sys, tarfile, urllib.parse, urllib.request

REPO = "https://packages.termux.dev/apt/termux-main/"
PREFIX = "data/data/com.termux/files/usr/"
MAIN = "qemu-system-aarch64-headless"
ANDROID_LIBS = {"libc.so", "liblog.so", "libm.so", "libdl.so", "libandroid.so", "libOpenSLES.so", "libEGL.so", "libGLESv2.so"}


def get(path):
    with urllib.request.urlopen(REPO + urllib.parse.quote(path), timeout=120) as r:
        return r.read()


def deb_files(deb):
    """Yields (path, link target or None, bytes) from a .deb without unpacking it to disk."""
    assert deb[:8] == b"!<arch>\n"
    pos = 8
    while pos < len(deb):
        name = deb[pos:pos + 16].decode().strip().rstrip("/")
        size = int(deb[pos + 48:pos + 58])
        body = deb[pos + 60:pos + 60 + size]
        pos += 60 + size + size % 2
        if name.startswith("data.tar"):
            with tarfile.open(fileobj=io.BytesIO(body), mode="r:*") as t:
                for m in t:
                    p = m.name.removeprefix("./")
                    if m.issym():
                        yield p, m.linkname, None
                    elif m.isfile():
                        yield p, None, t.extractfile(m).read()


def dynstr(elf):
    """Returns (offset, size) of the dynamic string table and the NEEDED names."""
    assert elf[:5] == b"\x7fELF\x02", "not a 64-bit ELF file"
    phoff, = struct.unpack_from("<Q", elf, 32)
    phentsize, phnum = struct.unpack_from("<HH", elf, 54)
    loads, dyn = [], None
    for i in range(phnum):
        t, _, off, va, _, fsz, _, _ = struct.unpack_from("<IIQQQQQQ", elf, phoff + i * phentsize)
        if t == 1: loads.append((va, off, fsz))
        if t == 2: dyn = (off, fsz)
    tags = [struct.unpack_from("<QQ", elf, dyn[0] + i) for i in range(0, dyn[1], 16)]
    addr = next(v for t, v in tags if t == 5)
    size = next(v for t, v in tags if t == 10)
    off = next(addr - va + o for va, o, n in loads if va <= addr < va + n)
    names = [elf[off + v:elf.index(b"\0", off + v)].decode() for t, v in tags if t == 1]
    return off, size, names


def android_name(n):
    m = re.fullmatch(r"(lib.+)\.so\.([0-9.]+)", n)
    return f"{m[1]}_{m[2]}.so" if m else n


def rename(elf, names):
    off, size, _ = dynstr(elf)
    table = elf[off:off + size]
    for n in names:
        new = android_name(n)
        if new != n:
            table = table.replace(b"\0" + n.encode() + b"\0", b"\0" + new.encode() + b"\0")
    assert len(table) == size
    return elf[:off] + table + elf[off + size:]


def main(out):
    out = pathlib.Path(out)
    out.mkdir(parents=True, exist_ok=True)
    index = {}
    for block in get("dists/stable/main/binary-aarch64/Packages").decode().split("\n\n"):
        d = dict(re.findall(r"^([A-Za-z0-9-]+): (.*)$", block, re.M))
        if d: index[d["Package"]] = d
    # links maps a library's link name to the file it points at.
    files, links, owner, todo, seen = {}, {}, {}, [MAIN], set()

    def load(pkg):
        d = index[pkg]
        deb = get(d["Filename"])
        assert hashlib.sha256(deb).hexdigest() == d["SHA256"], f"{pkg}: checksum mismatch"
        for p, link, data in deb_files(deb):
            if p.startswith(PREFIX + "lib/") or p == PREFIX + "bin/qemu-system-aarch64":
                n = p.rsplit("/", 1)[1]
                # Some packages keep private libraries one folder down; the top-level copy wins.
                top = p.count("/") == PREFIX.count("/") + 1
                target = link and link.rsplit("/", 1)[-1]
                if link:
                    if target != n: links[n] = target
                elif top or n not in files:
                    files[n], owner[n] = data, pkg

    # Read every dependency package, then keep only libraries that are actually linked.
    while todo:
        pkg = todo.pop()
        if pkg in seen or pkg not in index: continue
        seen.add(pkg)
        todo += [re.sub(r"[ (|].*", "", x.strip()) for x in index[pkg].get("Depends", "").split(",") if x.strip()]
    with concurrent.futures.ThreadPoolExecutor(8) as pool:
        list(pool.map(load, sorted(seen - {"python", "qemu-common"})))

    def resolve(n):
        real = n
        while real not in files and real in links: real = links[real]
        if real in files: owner[n] = owner[real]
        return files.get(real)

    need, keep = ["qemu-system-aarch64"], {}
    while need:
        n = need.pop()
        if n in keep or n in ANDROID_LIBS: continue
        data = resolve(n)
        if data is None: sys.exit(f"missing library: {n}")
        keep[n] = data
        need += dynstr(data)[2]
    for n, data in keep.items():
        name = "libqemu.so" if n == "qemu-system-aarch64" else android_name(n)
        (out / name).write_bytes(rename(data, keep))
    used = sorted({owner[n] for n in keep})
    (out.parent.parent / "qemu-packages.txt").write_text("".join(f"{p} {index[p]['Version']}\n" for p in used))
    print(f"{len(keep)} files, {sum(map(len, keep.values())) >> 20} MB, QEMU {index[MAIN]['Version']}")


main(sys.argv[1])
