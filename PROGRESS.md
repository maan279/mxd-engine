# Progress

Read this with `CLAUDE.md`. Only things tested on the real phone count as working.

## State on 2026-12-30

- GitHub repository made, signing keys made and stored as repository secrets. The keys are in `~/mxd-engine-keys` on the phone; the owner must back them up.
- GitHub build passes since `21dd7c1`. Two fixes were needed: a test that started in `/root`, and `hashFiles`, which stops at the `bin/runc` link.
- The phone runs GitHub's version code 34 (run 52816685985, engine `b80923c05271`), signed with the release key. The new engine was up after 11 s, contents identical. That run's full Docker checks passed.
- GitHub's file storage gives this phone only about 15 to 20 KB/s per connection, and connections drop. `scripts/fetch-artifact.py` uses eight at once and tries pieces again.

## This phone's kernel (read through root)

- Infinix X6853, Android 16, `6.12.38-android16-5-gb575a0b6e647-ab14355190-4k`, Magisk, SELinux enforcing. `su` runs in `u:r:magisk:s0`.
- Missing: `PID_NS`, `USER_NS`, `SYSVIPC` (so no IPC namespace), `POSIX_MQUEUE`, `CGROUP_PIDS`, `CGROUP_DEVICE`, `BRIDGE_NETFILTER`, `addrtype` match.
- Present: `NET_NS`, `MEMCG`, `CGROUP_BPF`, `OVERLAY_FS`, `VETH`, `BRIDGE`, `NF_NAT`, `TUN`, `BLK_DEV_LOOP`, `BINFMT_MISC`, `SECCOMP_FILTER`, ext4.
- cgroup v2 offers only `memory`. `cpu`, `cpuset`, `blkio` and `freezer` are on Android's v1 hierarchies.

## Phase 1

| # | Item | State |
| --- | --- | --- |
| 1 | Build passes, APK installs | done, GitHub build 3 installed as an update |
| 2 | Kernel gaps written down | done, above |
| 3 | Engine reaches "Running" | done. Docker 29.10.2, Compose 5.8.1, no SELinux denials seen after the first start. First start after an engine update 7.8 s, normal start 5.4 s. The very first start on an empty disk was not timed |
| 4 | nginx on a port, and on port 80 | both answer 200 on 127.0.0.1 with `curl`, and are closed on the Wi-Fi address with sharing off. The owner opened port 8080 in the phone's browser and saw the nginx page |
| 5 | Project from a template | done by the owner in the app: created, started, stopped and deleted. Its volume was kept, as the app says when deleting. Found: switching templates kept the first one's name. Fixed, not yet tested on the phone |
| 6 | Terminal with the owner's keyboard | done, the owner says typing, keys, paste, `nano` and `htop` work |
| 7 | `drive.py` | done: 29 passed, 0 failed, 2 skipped (cpu and pids limits, which Android keeps) |
| 8 | 30 minutes screen off, Wi-Fi to mobile data | screen off: passed on battery and Wi-Fi. Deep Doze from 16:25 to 16:47, screen off 21.6 of 29 minutes with short wake-ups. nginx and the engine kept running, no internet or DNS check failed, as root and as user 65534. A few checks that normally come every 20 to 37 s came 43 to 90 s apart, so the phone slows the engine down in deep sleep. The app was not exempt from battery optimisation. Change to mobile data: failed at first. Infinix had frozen the app (`cgroup.freeze` 1), so the engine kept asking the old Wi-Fi's name server; connections by address and nginx kept working. The root side now follows the network itself (`dns.go`). Tested with a real change from mobile data to Wi-Fi while the app was frozen: Wi-Fi came up at 17:49:54, the engine used its name server at 17:49:57, and one of 83 checks failed, at 17:49:08. Then on the full build, several changes between Wi-Fi and mobile data in both directions: 1 of 73 checks failed |
| 9 | Stop and start keeps data, nothing left behind | done. Clean stop takes 2 s and leaves no process, loop device, mount, control group or `binfmt_misc` entry. Containers, images and `/root` survived a stop, an engine update and a force-stop. `htop` was reinstalled after the update |
| 10 | Phone's own network unchanged | mobile data and hotspot work with the engine on, says the owner. iptables, ip6tables, routing rules, interfaces and `ip_forward` are identical with the engine on and off. The owner has no VPN, so that is not tested |
| 11 | Swipe away and force-stop | done. After a swipe the containers keep running and the app's service comes back in about 1 s. A force-stop ends everything cleanly |

## Notes

- Swiping the app out of recents kills it here, although its foreground service is running. That is Infinix's own cleaner: `dumpsys activity exit-info` says `Swipe-up clean`, `manual_swipUpClean`. Android doesn't restart the service afterwards. Locking the app in recents doesn't help: it was still killed by a direct swipe ("Clear all" with the lock on was not tried). The owner chose to keep containers running after a swipe. Written in `engine/agent/holder.go`, `Root.kt` and `EngineService.kt`; tested on the phone with the app and all its processes killed as root: nginx kept answering without a restart, and the app and its notification were back in about 2 s. Stop through the reconnected app (1.5 s) and force-stop (2.6 s) still end everything and leave nothing. A real swipe by the owner: Infinix killed the app (`manual_swipUpClean`), it was back about 1 s later, and nginx kept running. Android's own Stop button is not tested yet.
- Installing version code 9 over the running engine: the app came back by itself, the new engine replaced the old one and answered within 10 s, and nothing was lost. Containers without a restart policy have to be started again. The slow first start seen once after build 5 did not come back; that time the test was flooding Magisk with `su` calls.
- After that update the old engine wrote its last lines into the new log. Fixed in `Root.kt`, not on the phone yet.
- A container that publishes UDP 5353 can't get it on the phone: Android's own name service uses it. The engine logs it and carries on.
- The engine was started with `am start-foreground-service` through root in these tests, and once by the owner in the app.

- The virtual phone checks pass on GitHub since run 52739553399, commit `506725b`, including the left-over check.

## Phase 2 so far (2026-12-30)

| Part | State |
| --- | --- |
| Phone folder as `/phone` | Written. `TestShareForReal` passes on the phone. On version code 16 `/phone` shows the "sharing is off" note and can't be written. The owner picked a folder in the app: containers as user 0, 999 and 65532 read it and can't change it. With Read only off, users 0, 999 and 65532 create, change, rename and delete files, and the phone and containers see each other's changes |
| Tool store, image import and export | Written. The engine's side is tested on the phone (Kali was installed with `tool-install`), and the owner tried the screens: Tools, Terminal, Passwords, installing PostgreSQL, Save and Import all worked |
| AI agent workbench | Ran on the phone as one project: Agent SDK and CLI, LiteLLM (test model), LangGraph with PostgreSQL, Neo4j and tmux pass. Kali runs, has internet and can't reach the databases by name or address. The first MCP check failed because the check used the old name of a class; fixed, and all 6 checks pass |
| Container users from 10000 up | Android dropped their traffic. Found through LiteLLM (user 65532). With `users.go` all ten tested user numbers work, and a stress test passes as user 0 and 65532. Repeated on version code 16 |
| Images that must be process 1 | s6-overlay works: `linuxserver/nginx` starts, serves its page, stops in 4 s with exit code 0 and starts again on the phone. systemd is left out on purpose |
| Signals between containers | A container's root could end programs of other containers, and `linuxserver/nginx` ended the owner's nginx that way. Now a signal only passes inside the same container: checked on the phone with ordinary and privileged containers, also on version code 22. They can still see each other's processes when they run as the same user |
| New design, live processor and memory use | On the phone since version code 22. The memory numbers match `docker stats`. The owner still has to judge the look |

Other finds: `pip` gives up with a false version conflict when one download fails, so the workbench uses `uv` with retries.

- Version 27 on the phone, tested through the engine's API: volume backup and restore with a running Redis (old data, owners, modes and links come back; a cut-off file is refused and changes nothing; the container restarts), a network without internet, the zsh setup with its plugins and splash, the styled shells in a bash and a plain sh container, reading an online image's ports, and installing a small app with the store's installer and a project file in the store's format.
- Not tested by anyone yet: the new screens by hand, the file pickers for backup and restore, community apps and compose files installed from the store, the new key rows, and Update on Kali and the workbench (their terminals get the new look only after that).

- Version 31: Tools lists only what is installed, Browse is its own page, the terminal keeps its text size and has settings, tabs keep their state. Community apps are checked weekly on GitHub: 581 of 942 left after checks and merging. GitHub search from this phone (same steps in Python): "uptime monitor" gave 8 of 30 in 62 s; the app reuses connections, its own speed is not measured yet.
- Uptime Kuma from its GitHub project, with the app's own clone and install commands: runs, healthy, page opens, removed cleanly. Not tested by hand yet: installing from the Browse page itself.
- After 31, not on the phone yet: clearer warnings that deleting a project also deletes data in its folder (many GitHub projects save there).

- Settings editor (34): `.env` as a form (secrets hidden, settings the compose file asks for are listed), every other text file up to 256 KB, "Set it up first" for GitHub projects. Compose 5.8.1 on the phone reads the quoting that `EnvFile` writes back as the same text. Agent tests pass, including links that lead out of a project. On the phone, through the engine's file API: a missing required setting is reported, a password with `$`, `#` and a space arrives unchanged, a mounted file changes without a restart, a broken compose file leaves the containers running, links out of the project and binary files are refused. The editor's screens and "Set it up first" are not tested by hand yet.
- After 34, not on the phone and not tested there: Delete also works when the compose file has a mistake.
- The folder `mxdcheck-ed` on the phone is left from a test. The owner can delete it in the app.

## Next

Read the virtual phone's result of run 52784601632. The owner tries the new design. Then volumes and networks screens with volume backups.

The check "container can't see other processes" fails on the phone while other containers run as the same user. That is a known limit, not a fault of the build.
