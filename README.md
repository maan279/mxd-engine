# MXD Engine

Real Docker and Docker Compose on a rooted Android phone, on the kernel it already has.

Android phones leave out kernel features that Docker expects, so Docker normally refuses to run without a custom kernel. MXD Engine puts a masking layer between Docker and the phone instead: it takes out what the kernel can't do and puts something in its place. Nothing is flashed, no kernel module is loaded, and removing the app removes everything.

- **Official Docker at the phone's own speed.** Engine, Buildx and Compose are Docker's own builds, with one file name in dockerd changed on kernels that need it. There is no virtual machine.
- **Paste and run.** An image name, a `docker run` command, or a link to a compose file.
- **Fetches what is missing.** Images for PCs run through CPU emulation, and typing a tool the engine doesn't have installs it.
- **Keeps the phone's network as it is.** The engine has its own network, so Docker never touches Android's firewall or routing.
- **Published ports open on the phone**, and on your Wi-Fi if you allow it.
- **Works with other Docker tools.** Termux's `docker` command can connect to it.

Needs root (Magisk, KernelSU or APatch), a 64-bit ARM phone with Android 12 or later, and a few GB of free space.

## Limits

- On phones without PID namespaces, containers share the phone's process list. They can't see or signal everything on it, but the separation is weaker than on a PC. Only run images you trust, and be careful with `--privileged`.
- Images that run systemd don't work on those phones. Images from linuxserver.io and others built with s6-overlay do.
- Containers that run as the same user can see each other's processes and their settings, such as passwords given as environment variables. They can't end each other's processes.
- Android may keep the processor and process-count limits to itself. Then `cpus` and `pids_limit` are ignored instead of stopping the container.

## Build

GitHub Actions builds the APK on every push to `main`. See `.github/workflows/build.yml`.

## License

MXD Engine's own code is GPL-3.0. The APK also contains separate programs under their own licenses:

| Program | License | Source |
| --- | --- | --- |
| Docker Engine, Compose, Buildx, containerd, runc | Apache-2.0 | [Docker](https://github.com/docker), [containerd](https://github.com/containerd/containerd), [runc](https://github.com/opencontainers/runc) |
| slirp4netns | GPL-2.0 | [slirp4netns](https://github.com/rootless-containers/slirp4netns) |
| QEMU user emulators | GPL-2.0 | [binfmt](https://github.com/tonistiigi/binfmt) |
| Alpine Linux packages | various | [Alpine](https://gitlab.alpinelinux.org/alpine/aports) |

Docker is a trademark of Docker, Inc. This project is not affiliated with it.
