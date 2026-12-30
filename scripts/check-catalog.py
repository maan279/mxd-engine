"""Picks the apps from community catalogs that MXD Engine can run, and writes catalog/apps.json.

An app stays when every image has a version for 64-bit ARM and it asks for nothing the engine never
gives: Docker's socket, devices, full rights or the host's network. Nothing is started here, so this
says "can run", not "was tested". Runs every week on GitHub, see .github/workflows/catalog.yml.
"""
import collections, concurrent.futures as cf, json, re, sys, threading, time, urllib.error, urllib.parse, urllib.request
import yaml

SOURCE = "https://raw.githubusercontent.com/Lissy93/portainer-templates/main/templates.json"
NAMES = r"[a-z0-9][A-Za-z0-9._:/@-]*"
RESERVED = ("/var/run", "/run", "/proc", "/sys", "/dev", "/lib", "/boot")
INDEX = ", ".join(["application/vnd.oci.image.index.v1+json", "application/vnd.docker.distribution.manifest.list.v2+json",
                   "application/vnd.oci.image.manifest.v1+json", "application/vnd.docker.distribution.manifest.v2+json"])


class Skip(Exception):
    pass


def get(url, headers={}, tries=4):
    for n in range(tries):
        try:
            with urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": "mxd-engine-catalog", **headers}), timeout=30) as r:
                return r.read()
        except urllib.error.HTTPError as e:
            if e.code != 429 and e.code < 500 or n == tries - 1:
                raise
            time.sleep(min(60, int(e.headers.get("Retry-After") or 5 * 2 ** n)))
        except (urllib.error.URLError, TimeoutError, ConnectionError):
            if n == tries - 1:
                raise
            time.sleep(3)


def split(image):
    first, _, rest = image.partition("/")
    host, path = (first, rest) if rest and ("." in first or ":" in first or first == "localhost") else ("docker.io", image)
    path, _, digest = path.partition("@")
    name, _, tag = path.partition(":")
    if host in ("docker.io", "index.docker.io", "registry-1.docker.io"):
        host, name = "docker.io", name if "/" in name else "library/" + name
    return host, name, digest or tag or "latest"


def registry(host, name, ref):
    """Asks a registry other than Docker Hub, with an anonymous token if it wants one."""
    base, headers = f"https://{host}/v2/{name}", {"Accept": INDEX}
    try:
        m = json.loads(get(f"{base}/manifests/{ref}", headers))
    except urllib.error.HTTPError as e:
        ask = dict(re.findall(r'(\w+)="([^"]*)"', e.headers.get("WWW-Authenticate") or ""))
        if e.code != 401 or not ask.get("realm", "").startswith("https://"):
            raise
        q = urllib.parse.urlencode({"service": ask.get("service", ""), "scope": f"repository:{name}:pull"})
        t = json.loads(get(ask["realm"] + "?" + q))
        headers["Authorization"] = "Bearer " + (t.get("token") or t["access_token"])
        m = json.loads(get(f"{base}/manifests/{ref}", headers))
    if "manifests" in m:
        return {x.get("platform", {}).get("architecture") for x in m["manifests"]}
    return {json.loads(get(f"{base}/blobs/{m['config']['digest']}", headers)).get("architecture")}


seen, lock = {}, threading.Lock()


def look(image):
    """(has a 64-bit ARM version, downloads)"""
    with lock:
        job = seen.setdefault(image, cf.Future())
        mine = not hasattr(job, "taken")
        job.taken = True
    if mine:
        try:
            host, name, ref = split(image)
            pulls = 0
            if host == "docker.io":
                if ref.startswith("sha256:"):
                    raise Skip("fixed to one build")
                arch = {x["architecture"] for x in json.loads(get(f"https://hub.docker.com/v2/repositories/{name}/tags/{ref}"))["images"]}
                pulls = json.loads(get(f"https://hub.docker.com/v2/repositories/{name}/")).get("pull_count", 0)
            else:
                arch = registry(host, name, ref)
            job.set_result(("arm64" in arch, pulls))
        except Exception as e:
            job.set_exception(e)
    return job.result()


def fill(text, values):
    """What compose does with ${NAME:-default}."""
    def one(m):
        v = values.get(m[1]) or m[3]
        if not v:
            raise Skip("image depends on a setting")
        return v
    return re.sub(r"\$\{(\w+)(:?-([^}]*))?\}", one, text)


def check_stack(text, values):
    try:
        services = (yaml.safe_load(text) or {}).get("services")
    except (yaml.YAMLError, AttributeError):
        raise Skip("not a compose file")
    if not isinstance(services, dict) or not services:
        raise Skip("not a compose file")
    images = []
    for s in services.values():
        if not isinstance(s, dict):
            raise Skip("not a compose file")
        if "build" in s or not s.get("image"):
            raise Skip("has to be built")
        if s.get("privileged") or s.get("devices") or s.get("pid") == "host" or s.get("ipc") == "host":
            raise Skip("full rights or devices")
        if s.get("network_mode") == "host":
            raise Skip("host network")
        if "nvidia" in json.dumps(s, default=str):
            raise Skip("graphics card")
        for v in s.get("volumes") or []:
            source = str(v.get("source", "")) if isinstance(v, dict) else str(v).split(":")[0]
            if source.strip().startswith(RESERVED):
                raise Skip("system folders")
        images.append(fill(str(s["image"]), values))
    return images


def check(t):
    values = {e.get("name"): str(e.get("default") or e.get("set") or "") for e in t.get("env") or []}
    if t.get("type") == 2 or "swarm" in t["title"].lower() or "edge" in (t.get("categories") or []):
        raise Skip("for several servers")
    repo = t.get("repository")
    if repo:
        m = re.fullmatch(r"https://github\.com/([\w.-]+)/([\w.-]+?)(\.git)?/?", repo.get("url", ""))
        file = repo.get("stackfile", "").lstrip("/")
        if not m or not file or ".." in file:
            raise Skip("no compose file")
        images = check_stack(get(f"https://raw.githubusercontent.com/{m[1]}/{m[2]}/HEAD/{urllib.parse.quote(file)}").decode(), values)
    else:
        if t.get("privileged") or t.get("network") == "host":
            raise Skip("full rights or devices")
        if any(str(v.get("bind", "")).strip().startswith(RESERVED) for v in t.get("volumes") or [] if isinstance(v, dict)):
            raise Skip("system folders")
        images = [(t.get("image") or "").strip()]
    pulls = []
    for i in images:
        if not re.fullmatch(NAMES, i):
            raise Skip("bad image name")
        ok, n = look(i)
        if not ok:
            raise Skip("only made for PCs")
        pulls.append(n)
    keep = {k: t[k] for k in ("type", "title", "description", "categories", "image", "ports", "volumes", "env", "command", "note", "repository") if t.get(k)}
    # The app itself says how popular it is, not the database it brings along.
    return keep | {"pulls": max(pulls) if len(pulls) == 1 else min(pulls)}


def main():
    templates = json.loads(get(sys.argv[1] if len(sys.argv) > 1 else SOURCE))["templates"]
    kept, why = [], collections.Counter()

    def one(t):
        try:
            return check(t)
        except Skip as e:
            return str(e)
        except urllib.error.HTTPError as e:
            return f"gone or private ({e.code})"
        except Exception as e:
            return type(e).__name__

    with cf.ThreadPoolExecutor(12) as pool:
        for r in pool.map(one, templates):
            if isinstance(r, str):
                why[r] += 1
            else:
                kept.append(r)
    # The same app comes from several lists. One image is easier to set up than a compose file.
    best, images = {}, set()
    for a in sorted(kept, key=lambda a: ("image" not in a, -a["pulls"], len(a["title"]))):
        a["title"] = re.sub(r"\s*\((container|stack|docker|compose)\)|\s+(container|stack)$", "", a["title"], flags=re.I).strip()
        image = ":".join(split(a["image"])[:2]) if "image" in a else None
        if image in images and image is not None:
            continue
        images.add(image)
        best.setdefault(re.sub(r"[^a-z0-9]", "", a["title"].lower()), a)
    apps = sorted(best.values(), key=lambda a: -a["pulls"])
    print(f"{len(templates)} entries, {len(kept)} can run, {len(apps)} after removing doubles")
    for k, n in why.most_common():
        print(f"{n:5} {k}")
    if len(apps) < 100:
        sys.exit("Too few apps. Something is wrong, so the old list stays.")
    with open("catalog/apps.json", "w") as f:
        json.dump({"version": "3", "checked": time.strftime("%Y-%m-%d"), "source": SOURCE, "templates": apps}, f, ensure_ascii=False, separators=(",", ":"))


main()
