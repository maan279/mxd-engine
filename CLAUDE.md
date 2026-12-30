# MXD Engine: instructions for Claude Code

You are working on the owner's phone, in Termux, with root available through `su`. Read this whole file before changing anything.

## Goal

An open source Android app that runs real Docker with Compose, fully supported, and lets the user run any tool. The engine installs or updates whatever a tool needs. It should combine what similar apps do well and fill their gaps. It must work without root on Android 12 and up; root may only make it better.

The name is **MXD Engine**. Never call the app "Docker": that is a trademark.

## Rules

- **Ask the owner first**, every time, before: flashing or patching any partition, loading a kernel module, installing a Magisk or KernelSU module, changing a system setting, restarting the phone, or deleting the app's data (`pm clear`, uninstalling, or removing `data.img`).
- Reading is fine without asking: logs, `getprop`, `/proc`, the app's files.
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
| `/dev/kvm` | does not exist, and the hypervisor properties are empty |
| Off in the kernel | `PID_NS`, `USER_NS`, `CGROUP_PIDS`, `CGROUP_DEVICE`, `BRIDGE_NETFILTER` |
| On in the kernel | `NAMESPACES`, `NET_NS`, `MEMCG`, `OVERLAY_FS`, `VETH`, `BRIDGE`, `NF_NAT` |

Without `PID_NS` and `CGROUP_DEVICE`, Docker can't run on the phone's own kernel, even as root. So the engine is a virtual machine, and on this phone it runs by software emulation.

## How it works

```
App (Kotlin, Compose)
  EngineService  starts libqemu.so as a child process, watches it, forwards ports
     | QMP socket: files/engine/qmp.sock        | HTTP 127.0.0.1:23750 + bearer token
     v                                          v
  QEMU  ->  Linux VM:  mxd-agent (Go)  ->  /var/run/docker.sock  ->  official dockerd
```

| Path | What it is |
| --- | --- |
| `app/.../core/EngineService.kt` | Start, wait for Docker, port forwards, clean stop |
| `app/.../core/QemuCommand.kt` | The QEMU command line |
| `app/.../core/EngineApi.kt` | HTTP client, streamed commands, terminal connection |
| `app/.../core/RunInput.kt` | Turns an image name, pasted command or link into an action |
| `app/.../ui/` | Screens, and a small terminal emulator written for this app |
| `engine/Dockerfile`, `engine/rootfs/` | The VM's system: the official `docker:29-dind` image plus our boot scripts |
| `engine/agent/` | The only process the app talks to. `/_engine/...` is ours, everything else goes to the Docker API |
| `engine/build.sh` | Makes `kernel`, `system.img` and `version`. Needs Docker, so it runs on GitHub, not on the phone |
| `tools/fetch-qemu.py` | Takes QEMU and only the libraries it needs from Termux's packages |
| `engine/tests/run.sh` | The Docker and Compose checks, run inside the VM |

Files on the phone, in `/data/user/0/dev.mxd.engine/files/engine`: `system.img` (read-only system), `data.img` (the user's containers and files, sparse), `config.img` (token and DNS, written on every start), `qemu.log`, `console.log`.

### Decisions and reasons

- **VM, not proot or chroot.** Only a real kernel gives full Docker: bridge networks, limits, builds, privileged containers.
- **System image separate from the data disk.** App updates replace the system. Containers, `/root` and `/data` survive. Packages the user added are reinstalled in the background after an update.
- **Emulated core is `cortex-a76`, not `max`.** `max` adds pointer signing, which is slow to emulate.
- **KVM is used only if the app can open `/dev/kvm`.** This path has never been tested.
- **The agent needs a 256-bit token.** Any app on a phone can reach `127.0.0.1`, and Docker access is full control of the VM. The Docker API is never shared on the network, only published ports are.
- **Ports below 1024 move up by 10000** (80 becomes 10080), because Android doesn't let apps open them.
- **DNS servers come from Android.** Android has no `resolv.conf`, so QEMU's built-in DNS doesn't work there.
- **Library names.** Android only unpacks `lib*.so` from an APK, so `libz.so.1` is renamed `libz_1.so` in place, at the same length.
- **License GPL-3.0.** Don't copy code from Podroid: it is listed as GPL-2.0.

## What was tested, and what wasn't

Tested on a cloud PC on 2026-12-30, with the engine emulated by the PC build of QEMU 8.2:

- Docker 29.10.2 and Compose 5.8.1 start in 33 to 49 seconds.
- All 26 checks in `engine/tests/run.sh` pass: build, health checks, networks, volumes, secrets, configs, limits, profiles, scaling, restart policy, privileged, host network and PC (amd64) images.
- A missing command is installed and then run.
- Clean stop, start again and a simulated system update keep containers and `/root`.
- The app's API client, screens and terminal, driven against that running engine (`LiveScreensTest`), in a simulated Android 16.
- Termux's Android build of QEMU 11.1.4, as packaged here, runs against real Android system libraries, starts the engine's kernel, and accepts the port commands. It was too slow there to reach Docker.

**Not tested at all:**

- The app on any real phone, including starting QEMU from the app under Android's own restrictions.
- `EngineService`, the notification, start on boot, background limits, touch and keyboard input in the terminal.
- The GitHub workflow. Expect to fix something on its first run.
- Speed on the Note 40.
- KVM, Android 12 to 15, and other phones.
- Reinstalling the user's packages after a system update.

## Building

GitHub builds the APK: push to `main`, then `gh run watch`, then `bash scripts/install.sh`.

For a quick check on the phone before pushing:

```
gradle :app:testDebugUnitTest
```

The Android Gradle Plugin here is 9.5.3 and needs Gradle 9, not the 8.7 that MasterDM used. Termux's own `gradle` was 9.9.3. The project needs the SDK platform `android-37.2`, and `~/.gradle/gradle.properties` needs `android.aapt2FromMavenOverride=/data/data/com.termux/files/usr/bin/aapt2`. If Termux's `aapt2` is too old for that platform, skip local builds and use GitHub. `local.properties` needs `sdk.dir=/data/data/com.termux/files/home/android-sdk`.

To build a full APK on the phone, run `tools/get-engine.sh` first. It downloads the engine that GitHub built.

`gh workflow run build.yml` also boots the engine on GitHub and runs all the Docker checks. Do that after changing anything in `engine/`.

## Debugging on the phone

```
bash scripts/debug.sh
```

| Sign | Likely cause |
| --- | --- |
| `Permission denied` starting libqemu | The library wasn't unpacked. Check `useLegacyPackaging` and `ls $(pm path ...)/lib` |
| `library ... not found` in `qemu.log` | A renamed library is missing. Check `tools/fetch-qemu.py` output |
| Exit code 159, or `SIGSYS` in logcat | QEMU used a system call Android blocks for apps. Find which, then turn off the feature that uses it |
| Exit code 137 or 9 | Android killed it. Lower the memory, turn off battery limits, or see the phantom process limit |
| `console.log` stops at `preparing storage` | Slow first format, or `data.img` trouble |
| `console.log` is fine but the app waits | The agent. Inside the VM look at `/data/log/agent.log` and `/data/log/dockerd.log` |

## Work left, in order

### Phase 1: make it work on this phone

1. The GitHub build passes and the APK installs.
2. The engine starts from the app and reaches "Running". Record how long the first and second start take.
3. `nginx` runs, and its port opens in the phone's browser.
4. A project from a template starts, stops and is deleted.
5. The terminal works with the owner's keyboard: typing, backspace, Ctrl+C, arrows, paste, `nano`, `htop` (which should install itself).
6. The engine survives 30 minutes with the screen off. If Android kills it, find out why with `scripts/debug.sh`.
7. Stop, start again: containers and files are still there.
8. Run `engine/tests/drive.py http://127.0.0.1:23750 TOKEN`. Take the token from the app's "Copy setup commands".
9. Try 1, 2, 4 and 6 cores, and compare the time of the same command. Set the best default for this phone's two fast and six small cores.

### Phase 2: speed without a new kernel

- Build QEMU ourselves with the Android NDK, with only what the VM needs. Termux's build brings about 65 MB of libraries for sound and remote displays.
- Pin QEMU to the fast cores and compare.
- Save the VM's state after Docker is up, so later starts are quick. Test that Docker's clock and network recover.

### Phase 3: fill the gaps other apps leave

- Share a phone folder with containers.
- Show live CPU and memory for each container.
- Volumes and networks screens, and backup and restore of volumes to phone storage.
- A larger set of one-tap apps, kept as compose files in this repository.
- Several files per project, and `.env` editing.
- Update Docker without a new APK, falling back to the old version if the new one doesn't start.
- A weekly GitHub build that picks up new Docker releases.

### Phase 4: root Turbo mode (optional, risky)

Aim: run dockerd on the phone's own kernel, which would remove emulation. The dashboard can stay as it is, because it only needs the Docker API.

What published sources say (2026-12-30, nothing tried on this phone):

- A plain Magisk module can't switch on kernel options that were left out of the build. It can only load extra modules after a restart.
- **Kernel route, the better one.** `github.com/riza220201/infinix-hot-60-pro-kernel` is for another MT6789 phone, and its stock modules carry this phone's exact build id (`gb575a0b6e647-ab14355190`). Its README says it booted there and on other MT6789 phones with 6.12. It doesn't list container options, so ours must add them. Build from `android16-6.12-2025-09`; the newer LTS branch broke vendor modules there.
- **Module route.** `github.com/YueZh-Sec/droidspaces-lkm` covers android16-6.12, but is a pre-release. Its docs say Docker works only with host networking, and that it can stop a phone from booting.
- Droidspaces' docs say `SYSVIPC`, `IPC_NS` and `POSIX_MQUEUE` need kABI patches, and that `CGROUP_PIDS` and `CFS_BANDWIDTH` should stay off unless every module is rebuilt.
- KVM needs the bootloader's help, so a module or a new kernel isn't expected to add it. Whether `/dev/gzvm` exists on this phone hasn't been checked. Checking is read-only.

Steps, and stop at any that fails:

1. Finish phases 1 and 2 first. Turbo mode may turn out not to be needed.
2. Check those sources again. They may have changed.
3. Find the active slot and which partition holds the kernel (`boot` or `init_boot`). Read only.
4. **Ask the owner.** Then back up `boot`, `init_boot`, `vendor_boot` and `vbmeta` from both slots with `dd`, check each copy's SHA-256 against the partition, and have the owner copy them **off the phone**.
5. Confirm the owner has a computer with working fastboot and knows how to restore the backup. **Without that, stop here.**
6. Build the kernel on GitHub in its own repository. Compare its module list and symbol versions with the stock kernel before anything else.
7. **Ask again.** Prefer starting it once with `fastboot boot`, if the phone supports that, before flashing anything.
8. Only after it has run well: add a second engine to the app that starts the official static dockerd through `su`, and let the user choose.

Never flash a kernel that was built for another phone.
