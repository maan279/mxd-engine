#!/bin/sh
# Builds the three engine files the app ships: kernel, system image, agent (inside the image).
# Needs: docker with arm64 emulation, go, mksquashfs. Usage: engine/build.sh <output dir>
set -eu
cd "$(dirname "$0")"
OUT=$(mkdir -p "$1" && cd "$1" && pwd)
KERNEL_IMAGE=${KERNEL_IMAGE:-linuxkit/kernel:6.12.59}
DOCKER_IMAGE=${DOCKER_IMAGE:-docker:29-dind}
mkdir -p build
(cd agent && CGO_ENABLED=0 GOOS=linux GOARCH=arm64 go build -trimpath -ldflags '-s -w' -o ../build/berth-agent .)
docker pull -q --platform linux/arm64 "$DOCKER_IMAGE" >/dev/null
# Changes whenever our files or the official Docker image change; the VM uses it to notice updates.
v=$( { find rootfs Dockerfile agent -type f | sort | xargs cat; docker image inspect -f '{{.Id}}' "$DOCKER_IMAGE"; } | sha256sum | cut -c1-12)
docker build --platform linux/arm64 ${BUILD_FLAGS:-} --build-arg DOCKER_IMAGE="$DOCKER_IMAGE" --build-arg BERTH_VERSION="$v" -t berth-system .
c=$(docker create --platform linux/arm64 berth-system)
rm -f "$OUT/system.img"
# The archive goes straight into the image, so nothing is unpacked on the build machine.
docker export "$c" | mksquashfs - "$OUT/system.img" -tar -root-mode 755 -comp zstd -Xcompression-level 19 -b 256K -noappend -quiet -no-progress
docker rm "$c" >/dev/null
c=$(docker create --platform linux/arm64 "$KERNEL_IMAGE" /none)
docker cp -q "$c:/kernel" "$OUT/kernel"
docker rm "$c" >/dev/null
echo "$v" > "$OUT/version"
ls -l "$OUT"
