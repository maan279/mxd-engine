# Progress

Read this with `CLAUDE.md`. Only things tested on the real phone count as working.

## State on 2026-12-30

- GitHub repository made, signing keys made and stored as repository secrets. The keys are in `~/mxd-engine-keys` on the phone; the owner must back them up.
- GitHub build passes since `21dd7c1`. Two fixes were needed: a test that started in `/root`, and `hashFiles`, which stops at the `bin/runc` link.
- What runs on the phone now is the owner's supplied test APK, signed again with the release key (version code 1). The same app code as the first commit. Replace it with a GitHub build through `scripts/install.sh`.
- GitHub's file storage gives this phone only about 15 to 20 KB/s per connection, and connections drop. `scripts/fetch-artifact.py` uses eight at once and tries pieces again.

## This phone's kernel (read through root)

- Infinix X6853, Android 16, `6.12.38-android16-5-gb575a0b6e647-ab14355190-4k`, Magisk, SELinux enforcing. `su` runs in `u:r:magisk:s0`.
- Missing: `PID_NS`, `USER_NS`, `SYSVIPC` (so no IPC namespace), `POSIX_MQUEUE`, `CGROUP_PIDS`, `CGROUP_DEVICE`, `BRIDGE_NETFILTER`, `addrtype` match.
- Present: `NET_NS`, `MEMCG`, `CGROUP_BPF`, `OVERLAY_FS`, `VETH`, `BRIDGE`, `NF_NAT`, `TUN`, `BLK_DEV_LOOP`, `BINFMT_MISC`, `SECCOMP_FILTER`, ext4.
- cgroup v2 offers only `memory`. `cpu`, `cpuset`, `blkio` and `freezer` are on Android's v1 hierarchies.

## Phase 1

| # | Item | State |
| --- | --- | --- |
| 1 | Build passes, APK installs | build passes, resigned test APK installed. GitHub APK not installed yet |
| 2 | Kernel gaps written down | done, above |
| 3 | Engine reaches "Running" | Docker 29.10.2 and Compose 5.8.1 run, no SELinux denials. dockerd was ready about 3 s after its first start. Full start times not measured yet |
| 4 | nginx on a port, and on port 80 | both answer 200 on 127.0.0.1 with `curl`, and are closed on the Wi-Fi address with sharing off. The owner opened port 8080 in the phone's browser and saw the nginx page |
| 5 | Project from a template | not tested |
| 6 | Terminal with the owner's keyboard | not tested |
| 7 | `drive.py` | done: 29 passed, 0 failed, 2 skipped (cpu and pids limits, which Android keeps) |
| 8 | 30 minutes screen off, Wi-Fi to mobile data | not tested |
| 9 | Stop and start keeps data, nothing left behind | not tested |
| 10 | Phone's own network unchanged | not tested |
| 11 | Swipe away and force-stop | not tested |

## Next

Install the GitHub build, then items 5, 6 and 8 to 11.
