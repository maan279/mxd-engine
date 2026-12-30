# Progress

Read this with `CLAUDE.md`. Only things tested on the real phone count as working.

## State on 2026-12-30

- GitHub repository made, signing keys made and stored as repository secrets. The keys are in `~/mxd-engine-keys` on the phone; the owner must back them up.
- First GitHub build started.

## This phone's kernel (read through root)

- Infinix X6853, Android 16, `6.12.38-android16-5-gb575a0b6e647-ab14355190-4k`, Magisk, SELinux enforcing. `su` runs in `u:r:magisk:s0`.
- Missing: `PID_NS`, `USER_NS`, `SYSVIPC` (so no IPC namespace), `POSIX_MQUEUE`, `CGROUP_PIDS`, `CGROUP_DEVICE`, `BRIDGE_NETFILTER`, `addrtype` match.
- Present: `NET_NS`, `MEMCG`, `CGROUP_BPF`, `OVERLAY_FS`, `VETH`, `BRIDGE`, `NF_NAT`, `TUN`, `BLK_DEV_LOOP`, `BINFMT_MISC`, `SECCOMP_FILTER`, ext4.
- cgroup v2 offers only `memory`. `cpu`, `cpuset`, `blkio` and `freezer` are on Android's v1 hierarchies.

## Phase 1

| # | Item | State |
| --- | --- | --- |
| 1 | Build passes, APK installs | in progress |
| 2 | Kernel gaps written down | done, above |
| 3 | Engine reaches "Running" | not tested |
| 4 | nginx on a port, and on port 80 | not tested |
| 5 | Project from a template | not tested |
| 6 | Terminal with the owner's keyboard | not tested |
| 7 | `drive.py` | not tested |
| 8 | 30 minutes screen off, Wi-Fi to mobile data | not tested |
| 9 | Stop and start keeps data, nothing left behind | not tested |
| 10 | Phone's own network unchanged | not tested |
| 11 | Swipe away and force-stop | not tested |

## Next

Install the first build, then start the engine.
