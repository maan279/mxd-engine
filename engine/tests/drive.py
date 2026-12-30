#!/usr/bin/env python3
"""Copies the tests into a running engine and runs them. Usage: drive.py URL TOKEN"""
import json, pathlib, sys, urllib.request
base, token = sys.argv[1:3]
here = pathlib.Path(__file__).parent
op = urllib.request.build_opener(urllib.request.ProxyHandler({}))
def req(method, path, body=None):
    return op.open(urllib.request.Request(base + path, body, {"Authorization": "Bearer " + token}, method=method), timeout=1500)
for f in [here / "run.sh", *(here / "stack").iterdir()]:
    req("PUT", f"/_engine/projects/selftest/file?path={f.relative_to(here)}", f.read_bytes())
last = b""
for line in req("POST", "/_engine/run", json.dumps({"argv": ["sh", "run.sh"], "project": "selftest"}).encode()):
    if line.startswith(b"\0exit"): last = line
    else: print(line.decode(errors="replace"), end="", flush=True)
sys.exit(int(last.split()[1]) if last else 1)
