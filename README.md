# MXD Engine

Real Docker and Docker Compose on an Android phone, without root.

MXD Engine starts a small Linux virtual machine inside the app and runs the official Docker Engine and Compose in it. Paste an image name, a `docker run` command, or a link to a compose file, and it runs.

- **Official Docker.** Engine, containerd, Buildx and Compose are Docker's own unmodified builds.
- **Fetches what is missing.** Images for PCs run through CPU emulation, and typing a tool the engine doesn't have installs it.
- **Published ports open on the phone**, and on your network if you allow it.
- **Works with other Docker tools.** Termux's `docker` command can connect to it.

Needs a 64-bit ARM phone with Android 12 or later, about 4 GB of memory or more, and a few GB of free space.

Phones that don't offer hardware virtualization run the engine through software emulation. That works, but heavy containers are slow.

## Build

GitHub Actions builds the APK on every push to `main`. See `.github/workflows/build.yml`.

## License

MXD Engine's own code is GPL-3.0. The APK also contains separate programs under their own licenses:

| Program | License | Source |
| --- | --- | --- |
| QEMU and its libraries | GPL-2.0 and others | [Termux packages](https://github.com/termux/termux-packages), versions in `qemu-packages.txt` |
| Linux kernel | GPL-2.0 | [LinuxKit](https://github.com/linuxkit/linuxkit), version in `engine/build.sh` |
| Docker Engine, Compose, Buildx | Apache-2.0 | [Docker](https://github.com/docker) |
| Alpine Linux packages | various | [Alpine](https://gitlab.alpinelinux.org/alpine/aports) |

Docker is a trademark of Docker, Inc. This project is not affiliated with it.
