#!/usr/bin/env python3
"""Downloads a file that a GitHub build saved. Usage: fetch-artifact.py RUN_ID NAME OUT.zip

Uses a few connections at once and tries pieces again, because phone connections are slow and drop.
"""
import concurrent.futures as cf, hashlib, json, os, subprocess, sys, threading, time, urllib.error, urllib.request

run, name, out = sys.argv[1:4]
PIECE, WORKERS, TRIES = 2 << 20, 8, 12
gh = lambda *a: subprocess.run(["gh", *a], check=True, capture_output=True, text=True).stdout.strip()
repo = gh("repo", "view", "--json", "nameWithOwner", "--jq", ".nameWithOwner")
found = [a for a in json.loads(gh("api", f"repos/{repo}/actions/runs/{run}/artifacts"))["artifacts"] if a["name"] == name and not a["expired"]]
if not found:
    sys.exit(f"Build {run} has no file called {name} any more. Start a new one: gh workflow run build.yml")
art = found[0]
size, token = art["size_in_bytes"], gh("auth", "token")


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *a):
        return None


lock, link = threading.Lock(), ["", 0.0]


def url():
    """GitHub's download link works for a few minutes. The login goes to GitHub only, not to the storage."""
    with lock:
        if time.time() - link[1] > 240:
            r = urllib.request.Request(art["archive_download_url"], headers={"Authorization": "Bearer " + token})
            try:
                urllib.request.build_opener(NoRedirect).open(r, timeout=30)
                raise OSError("GitHub gave no download link")
            except urllib.error.HTTPError as e:
                if e.code != 302:
                    raise
                link[:] = [e.headers["Location"], time.time()]
        return link[0]


done = 0


def piece(start):
    global done
    want, got, tries = min(PIECE, size - start), b"", 0
    while len(got) < want:
        before = len(got)
        try:
            r = urllib.request.Request(url(), headers={"Range": f"bytes={start + before}-{start + want - 1}"})
            with urllib.request.urlopen(r, timeout=30) as f:
                if f.status != 206:
                    raise OSError(f"unexpected answer {f.status}")
                while b := f.read(16384):
                    got += b
        except OSError:
            tries = 0 if len(got) > before else tries + 1
            if tries >= TRIES:
                raise
            time.sleep(min(2 * tries + 1, 15))
    with lock:
        os.pwrite(fd, got, start)
        done += want
        print(f"{done >> 20} of {size >> 20} MB", flush=True)


fd = os.open(out, os.O_RDWR | os.O_CREAT | os.O_TRUNC, 0o600)
try:
    with cf.ThreadPoolExecutor(WORKERS) as pool:
        list(pool.map(piece, range(0, size, PIECE)))
except OSError as e:
    sys.exit(f"The download keeps failing ({e}). Check the connection and run this again.")
want = art.get("digest", "")
if want.startswith("sha256:"):
    with open(out, "rb") as f:
        if hashlib.file_digest(f, "sha256").hexdigest() != want[7:]:
            sys.exit("The download is damaged. Run this again.")
    print("Download checked")
