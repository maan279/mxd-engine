# MXD Engine: instructions for Claude Code

You are working on the owner's phone, in Termux, with root available through `su`. Read this whole file before changing anything.

## Goal

An open source Android app that runs real Docker with Compose, fully supported, and lets the user run any tool. The engine installs or updates whatever a tool needs. It should combine what similar apps do well and fill their gaps. It is **only for rooted phones**, Android 12 and up. The owner decided this on 2026-12-30: there is no version without root and no virtual machine.

It must run on the kernel the phone already has. The owner doesn't want a custom kernel, because it could brick the phone.

The name is **MXD Engine**. Never call the app "Docker": that is a trademark.

## Rules

- **Never flash a kernel**, and don't suggest it as the fix for a problem here.
- **Ask the owner first**, every time, before: changing any partition, loading a kernel module, installing a Magisk or KernelSU module, changing a system setting (`settings put`, `setprop`, `sysctl`, anything in `/proc/sys` outside the engine), restarting the phone, or deleting the app's data (`pm clear`, uninstalling, or removing `data.img`).
- Reading is fine without asking: logs, `getprop`, `/proc`, the app's files.
- The app must leave the phone as it found it. Everything the engine sets up lives in its own namespaces, its own control group and its own folder. Keep it that way. See "What touches the phone" below.
- Never commit keys, tokens or anything from `~/mxd-engine-keys`. Never print the engine token in a commit, issue or log you share.
- Say what you tested and what you didn't. "It compiles" is not "it works".
- After changing Kotlin run the unit tests. After changing `engine/agent` run `go vet . && go test .` there.
- User-facing text is plain, short and in sentence case. Say what happened and what to do next.
- In Kotlin comments never write a slash followed by a star inside a path or pattern: Kotlin opens a nested comment. This broke MasterDM's build once.

## The phone

From the owner's own output on 2026-12-30:

| Fact | Value |
| --- | --- |
| Model | Infinix Note 40 (X6853), rooted, Helio G99 family (MT6789) |
| Android | 16 |
| Kernel | `6.12.38-android16-5-gb575a0b6e647-ab14355190-4k` |
| Memory | 7.5 GB, about 2.2 GB available |
| Free storage | 88 GB |
| Off in the kernel | `PID_NS`, `USER_NS`, `CGROUP_PIDS`, `CGROUP_DEVICE`, `BRIDGE_NETFILTER` |
| On in the kernel | `NAMESPACES`, `NET_NS`, `MEMCG`, `OVERLAY_FS`, `VETH`, `BRIDGE`, `NF_NAT` |

Google's public settings for the same kernel version also leave out `SYSVIPC`, `IPC_NS`, `POSIX_MQUEUE`, the `addrtype` firewall match and `SQUASHFS`. The phone's maker may have changed some of that. `scripts/debug.sh` shows what is really missing.

## How it works

```
App (Kotlin, Compose)
  EngineService: su -c "libmxd.so native start DIR", then HTTP to 127.0.0.1:23750 with a token
        |
  libmxd.so as root, in a private mount namespace ("the phone side")
        |- loop devices: system.img (read-only) and data.img
        |- slirp4netns: carries the engine's outgoing traffic as ordinary connections
        |- forwarder:   carries the API and published ports in
        v
  The engine's system: own root, mounts, network, name and control group; same kernel
        dockerd (official)  <-  mxd-agent socket (drops limits the kernel can't do)  <-  mxd-agent (API)
           |- "runc"     our wrapper edits each container's settings, then starts the real runc
           |- "iptables" our wrapper skips rules the kernel can't hold, then runs the real one
```

| Path | What it is |
| --- | --- |
| `app/.../core/Root.kt` | Everything that goes through `su` |
| `app/.../core/EngineService.kt` | Start, wait for Docker, watch, clean stop |
| `app/.../core/EngineFiles.kt` | Unpacks `system.img`, grows `data.img`, writes `native.json` |
| `app/.../core/EngineApi.kt` | HTTP client, streamed commands, terminal connection |
| `app/.../core/RunInput.kt` | Turns an image name, pasted command or link into an action |
| `app/src/main/assets/tools/` | The tools of the store: `catalog.json` and one folder of project files for each |
| `app/.../core/Tools.kt`, `ui/Store.kt` | The store: installs a tool as a project, makes its passwords |
| `engine/rootfs/usr/lib/mxd/tool-install` | Downloads and starts a tool inside the engine, with retries. Goes on without the app |
| `app/.../ui/` | Screens (`Home.kt`, `Store.kt`, `Screens.kt`), `Theme.kt`, and a small terminal emulator written for this app |
| `engine/agent/native.go` | The phone side: checks, mounts, namespaces, start and stop |
| `engine/agent/holder.go` | Follows the app: stop, killed app, taking hold again |
| `engine/agent/forward.go` | Published ports and sharing changes while running |
| `engine/agent/dns.go` | Follows the phone's network and passes on its name server |
| `engine/agent/share.go` | Shows the one phone folder the owner picked to containers, as `/phone` |
| `engine/agent/users.go` | Answers some kernel calls for containers: connections of users that Android's traffic filter blocks, signals, and "am I process 1" |
| `engine/agent/stats.go` | Live memory and processor use of each container, read from the control groups |
| `engine/agent/files.go` | Lists, reads and saves the files of a project. Saves in place, because a container that mounts one file keeps the old one when it is replaced |
| `engine/agent/volumes.go` | Lists volumes, and backs up and restores them as `.tar.gz`. Containers that use one are stopped meanwhile |
| `app/.../core/Catalog.kt` | The online part of the store: community catalogs, Docker Hub search, and turning an entry into a project |
| `app/.../core/Finder.kt`, `ui/Browse.kt` | The Browse page, and the checks that keep out what can't run |
| `app/.../core/EnvFile.kt`, `ui/Edit.kt` | The project editor: settings as a form, all other files as text |
| `app/.../ui/Storage.kt` | Volumes and networks screens |
| `engine/rootfs/etc/zsh/zshrc`, `usr/lib/mxd/splash` | The terminal's look. Containers get theirs from `assets/tools/common/` |
| `engine/agent/runc.go` | **The masking layer for containers** |
| `engine/agent/filter.go` | Drops limits Android keeps for itself from Docker API calls |
| `engine/agent/server.go` | `/_engine/...` is ours, everything else goes to the Docker API |
| `engine/shim/sysvshm.c` | Shared memory calls for programs like PostgreSQL, loaded into containers |
| `engine/rootfs/usr/lib/mxd/` | `storage` prepares the disk, `init` runs the services, `bin/` holds the wrappers |
| `engine/Dockerfile`, `engine/build.sh` | The system image, from the official `docker:29-dind`. Needs Docker, so it is built on GitHub |
| `engine/tests/run.sh` | The Docker and Compose checks, run inside the engine |
| `engine/tests/phone/` | A virtual phone with Google's kernel, to run those checks without a real one |

One Go program does all jobs. It is `libmxd.so` in the APK, because Android only unpacks files with such names, and `mxd-agent` and `runc` in the system image.

Files on the phone, in `/data/user/0/dev.mxd.engine/files/engine`: `system.img`, `data.img` (the user's containers and files; sparse), `native.json` (token, DNS, sharing), `engine.log`, `control.sock` while it runs.

### What the masking layer does

Every part checks the kernel first. On a kernel that has the feature, nothing is changed.

| Missing | What happens instead |
| --- | --- |
| PID namespaces | The container shares the process list. `/proc` hides processes that aren't its own (`hidepid=2`). A seccomp rule refuses `kill(-1)`, which would signal the whole phone. Every other `kill`, `tkill`, `rt_sigqueueinfo` and `pidfd_open` goes to `users.go`, which only lets it through to processes of the same container. Found on 2026-12-30, when a linuxserver.io image ended the nginx of another container. `tgkill` isn't judged, because Go and Java programs use it all the time. The main process of an s6-overlay image is told that it is process 1. systemd isn't, on purpose: when it shuts down it ends every process it can see. When the container ends, containerd ends everything in its control group |
| IPC namespaces, System V memory, message queues | The namespace and the `mqueue` mount are left out. `libsysvshm.so` provides `shmget` and friends on top of `/dev/shm` |
| User namespaces | Left out. Docker doesn't use them by default |
| `pids`, `cpu` and other control groups Android keeps | The limit is dropped before Docker sees it, because Docker would refuse the container |
| Traffic of users from 10000 up, which Android's filter drops (65534 is an exception, so don't test with it) | `users.go` makes their sockets and accepts their connections as root, through seccomp notifications. Costs about 0.3 ms per connection. The filter goes by who made the socket, can't be overridden in a lower control group, and must not be removed |
| `addrtype` firewall match | Docker's rule is skipped. `docker-proxy` serves published ports anyway |

Restarting, loading kernel modules and `kexec` are refused for every container, privileged ones too.

Known limits, also in `README.md`: images that run systemd don't work; containers running as the same user can see each other's processes, with their settings, because the kernel compares users and not containers; System V semaphores and message queues don't exist; the shared memory library isn't loaded into statically linked programs or PC (amd64) images; IPv6 inside the engine has no address translation. Isolation is weaker than on a PC.

### What touches the phone

While the engine runs: a control group `/sys/fs/cgroup/mxd`, two loop devices, one listening port per published port, and three `binfmt_misc` entries named `mxd-qemu-*`. Those entries let the kernel start PC programs, and are the only part the whole phone can notice. All of it is removed on a clean stop. After a crash the control group and the entries stay until the next start or a phone restart, and do nothing.

### Decisions and reasons

- **Own network plus `slirp4netns`, not Android's network.** Docker rewrites firewall rules and turns on routing. On Android's network that could break mobile data, VPNs and hotspot. It costs some network speed.
- **`pivot_root`, then the phone's files are detached.** Even a privileged container finds no path to Android's files. `/dev` holds only harmless devices, so the phone's partitions are not offered.
- **ext4 for both images.** Android kernels lack squashfs. Docker's storage also can't sit directly on the phone's f2fs data partition, because overlay refuses folders that ignore case.
- **System image separate from the data disk.** App updates replace the system. Containers, `/root` and `/data` survive. Packages the user added are reinstalled in the background.
- **The engine outlives a killed app, but never runs unseen.** The owner decided this on 2026-12-30, because Infinix kills the app when it is swiped away. The app writes `stop` on its line to the engine when the user stops it. If the line just breaks, the engine keeps the containers running and starts the app's service again, which takes hold through `native attach`. It stops cleanly after a force-stop, a removal, Android's own Stop button, 30 seconds without the app, or the sixth loss in 5 minutes. A folder that doesn't belong to an app, as in the virtual phone, stops at once. See `engine/agent/holder.go`.
- **The API needs a 256-bit token.** Any app can reach `127.0.0.1`, and Docker access here is root access. The Docker API is never shared on the network, only published ports are.
- **DNS comes from Android** and follows network changes. The root side asks Android itself (`engine/agent/dns.go`), tries the servers and gives the first that answers to `slirp4netns`. It can't be left to the app: Infinix freezes it in the background although its foreground service runs. Never let the engine depend on the app being awake. The servers the app writes to `native.json` are only for the start and as a fallback.
- **The phone folder goes through a small FUSE file system** (`engine/agent/share.go`), on by choice and read only by default. Android's storage refuses every user except root and its own, so a plain mount would fail for most containers. It works on Android's storage view (`/mnt/user/...`), not on `/data/media`: there, other apps kept seeing deleted files and could be locked out. The owner agreed to this on 2026-12-30. To test it for real, see `TestShareForReal`.
- **Tools are not part of the app.** The app only carries their project files; images are downloaded, or imported from a file made with `docker save`. The owner decided on 2026-12-30 that the engine itself stays inside the APK (about 121 MB). Only list a tool after it ran on a real phone, and give the measured size and memory.
- **The look.** Four tabs: Home, Tools, Terminal, Engine. Home answers "what runs, and what does it cost my phone": one memory bar, one section for each project. A project has one colour everywhere, and those colours are used for nothing else. Yellow is for the main action. Lists sit straight on the background instead of in cards; details open in a sheet. The typeface is Instrument Sans (`licenses/`). `PreviewTest` saves pictures of all screens, dark, light and small with large text; GitHub keeps them as `previews`. Look at them after every change to a screen.
- **Tools shows what is installed, Browse is a page of its own** (the owner asked for this on 2026-12-30) and only lists what the engine can run. `core/Finder.kt` checks GitHub projects and Docker Hub images on the phone; `scripts/check-catalog.py` checks the community apps every week on GitHub (`catalog/apps.json`). "Can run" means: a version for 64-bit ARM exists and nothing is asked for that the engine never gives. It doesn't mean tested.
- **The store has layers.** Tested tools come first; their list is read from `main` on GitHub, so a new one in `assets/tools/` reaches every installed app without an update. That also means: only push a tool to `main` after it ran on a phone. Below them are community apps in Portainer's format, GitHub projects with a compose file, and Docker Hub images. Entries that want Docker's socket, devices, the host network or full rights are left out, and compose files are shown before they start.
- **The terminal follows the owner's Termux** (asked for on 2026-12-30): neon green on near black, JetBrains Mono Nerd Font, a two-line prompt. It must never show the owner's name; the prompt says `root@mxd`.
- **License GPL-3.0.** Don't copy code from Podroid: it is listed as GPL-2.0.

- **One name in dockerd is changed** on kernels without PID namespaces, at the first start (`engine/agent/dockerd.go`). Docker's builder looks at `/proc/N/ns/pid` and refuses to start without it. The copy looks at another file of the same kind. Everything else is Docker's official build. If a new Docker version drops that lookup, the official file is used as it is.

## What was tested, and what wasn't

Tested on 2026-12-30 in a virtual phone (`engine/tests/phone/`): Google's own Android 16 kernel, version 6.12.38, built from `android16-6.12-2025-09` with Google's settings for everything that matters here, and control groups split the way Android does it. It is emulated on a PC, so its speed says nothing about the phone.

- Docker 29.10.2 and Compose 5.8.1 start directly on that kernel.
- `engine/tests/run.sh`: every check that applies passes. That covers builds, health checks, networks, volumes, secrets, configs, the memory limit, profiles, scaling, restart policy, privileged containers, host network and PC (amd64) images. The processor and process-count limits are skipped, because Android keeps those.
- PostgreSQL 18 starts and answers, both its Alpine and its Debian image.
- A container can't see other processes, can't signal everything, and leaves no process behind when it is removed.
- After a stop, no process, mount, loop device, control group, port or `binfmt_misc` entry is left. Images are still there after starting again.
- Changed DNS servers and the sharing switch reach a running engine. The engine stops cleanly when the app's side goes away.
- The app's screens, API client and terminal, driven against that engine (`LiveScreensTest`).
- Unit tests for the agent and the app. The APK builds.

**Not tested at all:**

- Any real phone. In particular `su` from the app, SELinux, and what Infinix changed in the kernel.
- `EngineService`, the notification, start on boot, background limits, touch and keyboard input in the terminal.
- Android's own network rules together with the engine's traffic, and changes between Wi-Fi and mobile data.
- The GitHub workflow. Expect to fix something on its first run.
- Android 12 to 15 and other kernels, KernelSU and APatch.
- Reinstalling the user's packages after a system update, in this version.

## Building

GitHub builds the APK: push to `main`, then `gh run watch`, then `bash scripts/install.sh`.

For a quick check on the phone before pushing:

```
gradle :app:testDebugUnitTest
```

The Android Gradle Plugin here is 9.5.3 and needs Gradle 9, not the 8.7 that MasterDM used. Termux's own `gradle` was 9.9.3. The project needs the SDK platform `android-37.2`, and `~/.gradle/gradle.properties` needs `android.aapt2FromMavenOverride=/data/data/com.termux/files/usr/bin/aapt2`. If Termux's `aapt2` is too old for that platform, skip local builds and use GitHub. `local.properties` needs `sdk.dir=/data/data/com.termux/files/home/android-sdk`.

To build a full APK on the phone, run `tools/get-engine.sh` first. It downloads the engine that GitHub built.

`gh workflow run build.yml` also runs all Docker checks in the virtual phone. Do that after changing anything in `engine/`. The first run builds the test kernel and is slow.

For a quick test of a change in `engine/agent` that only concerns the phone side, skip the download: build it with `CGO_ENABLED=0 GOOS=linux GOARCH=arm64 go build -trimpath -ldflags '-s -w'`, replace `lib/arm64-v8a/libmxd.so` in the last APK, then `zipalign -p 4` and sign it with the release key. The copy inside `system.img` and the engine's version stay the old ones, so stop the engine in the app and start it again, or the app takes hold of the old one. Install a GitHub build afterwards.

## Debugging on the phone

```
bash scripts/debug.sh
```

`engine.log` shows the start step by step. A line with `FATAL` says why it stopped; the app shows the same text. To see more, stop the engine in the app and start it by hand, as root, with `libmxd.so native start /data/user/0/dev.mxd.engine/files/engine`. Without the app's input pipe, set `stopWithStdin` to false in `native.json` or keep standard input open.

| Sign | Likely cause |
| --- | --- |
| "Root access was refused" | The root manager's list, or its question was missed. KernelSU doesn't ask: the owner must allow the app there |
| `native check` lists something under `missing` | The kernel really can't run this. Look for another way before giving up |
| `cannot join a control group` | Another program manages `/sys/fs/cgroup`. Look at its mount options and `cgroup.subtree_control` |
| `Permission denied` although root | SELinux. Look for `avc: denied` and which domain `su` runs in. Don't turn SELinux off |
| No internet in the engine | `slirp4netns` lines in `engine.log`. Then try `nslookup` and `curl` from the app's terminal |
| Connections of one container hang, others work | It runs as a user from 10000 up and the helper isn't running: see `/data/log/users.log` in the engine and `engine/agent/users.go`. Compare with the same container as root |
| A container can't start: `runc` or `OCI runtime` error | The masking layer. The bundle's `config.json` is in `/run/docker/containerd/daemon/io.containerd.runtime.v2.task/moby/ID/` |
| A container complains about process 1 | systemd is a known limit. For s6-overlay see `wantsProcess1` in `engine/agent/users.go` and `/data/log/users.log` |
| Exit code 137 | Killed for memory. See `dmesg` |

## Work left, in order

### Phase 1: make it work on this phone

1. The GitHub build passes and the APK installs.
2. `scripts/debug.sh` shows what this kernel lacks. Write it in `PROGRESS.md`.
3. The engine starts from the app and reaches "Running". Record how long the first and second start take.
4. `nginx` runs, and its port opens in the phone's browser. Port 80 works too.
5. A project from a template starts, stops and is deleted.
6. The terminal works with the owner's keyboard: typing, backspace, Ctrl+C, arrows, paste, `nano`, `htop` (which should install itself).
7. Run `engine/tests/drive.py http://127.0.0.1:23750 TOKEN`. Take the token from the app's "Copy setup commands".
8. The engine survives 30 minutes with the screen off, and a change from Wi-Fi to mobile data.
9. Stop, start again: containers and files are still there. After the stop, no engine process, loop device, `mxd` control group or `mxd-` entry is left.
10. Mobile data, Wi-Fi, hotspot and any VPN of the owner work the same with the engine on and off.
11. Swipe the app away: containers keep running and the notification comes back. Force-stop it: containers stop cleanly.

### Phase 2: fill the gaps other apps leave

- Share a phone folder with containers. Mount it from the phone side, and only the folder the owner picks.
- Done on 2026-12-30: phone folder, tool store, image import, live processor and memory use, s6-overlay images. Still open: tell the user why when a systemd image is started.
- If the helper in `users.go` ever ends, running containers lose the calls it answers until they restart. Find a way to hand its lines over.
- More tools for the store. n8n, Uptime Kuma and Gitea are still simple templates under New project.
- An optional memory limit for the whole engine, so heavy containers can't push other apps out.
- Update Docker without a new APK, falling back to the old version if the new one doesn't start.
- A weekly GitHub build that picks up new Docker releases.
- Faster container networking than `slirp4netns`, as long as the phone's own network stays untouched.
