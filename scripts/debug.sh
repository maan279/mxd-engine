#!/usr/bin/env bash
# Collects what is needed to debug MXD Engine on a rooted phone. Reads only; prints to the screen.
d=/data/user/0/dev.mxd.engine/files/engine
r() { echo "== $1"; su -c "$2" 2>&1 | tail -n "${3:-40}"; }
r "phone" "getprop ro.product.model; getprop ro.build.version.release; uname -r; getenforce"
r "app process" "ps -A -o PID,PPID,RSS,ETIME,NAME | grep -E 'mxd|libqemu'"
r "engine files" "ls -ls $d"
r "QEMU output" "cat $d/qemu.log"
r "VM console" "cat $d/console.log"
r "app log" "logcat -d -v time | grep -E 'MxdEngine|AndroidRuntime.*mxd|dev.mxd.engine'" 80
r "security denials" "logcat -d | grep avc: | grep -E 'mxd|libqemu'" 20
r "killed processes" "logcat -d -b events | grep -E 'am_kill|am_proc_died' | grep mxd" 20
r "phantom process limit" "settings get global settings_enable_monitor_phantom_procs"
