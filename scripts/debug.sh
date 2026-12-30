#!/usr/bin/env bash
# Collects what is needed to debug MXD Engine on this phone. Reads only; prints to the screen.
d=/data/user/0/dev.mxd.engine/files/engine
r() { echo "== $1"; su -c "$2" 2>&1 | tail -n "${3:-40}"; }
r "phone" "getprop ro.product.model; getprop ro.build.version.release; uname -r; getenforce; id"
r "what the kernel lacks" "\$(dirname \$(pm path dev.mxd.engine | head -1 | cut -d: -f2))/lib/arm64/libmxd.so native check $d"
r "control groups" "cat /sys/fs/cgroup/cgroup.controllers; grep cgroup /proc/mounts"
r "engine processes" "for p in \$(cat /sys/fs/cgroup/mxd/supervisor/cgroup.procs /sys/fs/cgroup/mxd/system/init/cgroup.procs); do ps -o PID,PPID,RSS,ETIME,ARGS -p \$p | tail -n +2; done"
r "engine files" "ls -ls $d"
r "engine log" "cat $d/engine.log" 60
r "app log" "logcat -d -v time | grep -E 'MxdEngine|AndroidRuntime.*mxd|dev.mxd.engine'" 80
r "security denials" "logcat -d | grep avc: | grep -iE 'mxd|magisk|su:'" 20
r "killed processes" "logcat -d -b events | grep -E 'am_kill|am_proc_died' | grep mxd" 20
r "kernel messages" "dmesg | grep -iE 'mxd|loop|ext4|overlay|binfmt|tap0|oom'" 30
# Docker's own logs are on the engine's disk, so ask the engine for them.
token=$(su -c "cat $d/native.json" 2>/dev/null | sed -n 's/.*"token":"\([^"]*\)".*/\1/p')
echo "== Docker log"
curl -s -m 10 -H "Authorization: Bearer $token" -X POST -d '{"argv":["tail","-n","60","/data/log/dockerd.log"],"project":""}' http://127.0.0.1:23750/_engine/run | tr -d '\0'
echo
