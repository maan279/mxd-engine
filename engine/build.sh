#!/bin/sh
# Builds the engine files the app ships: the system image and the starter program.
# Needs: docker with arm64 emulation, go, aarch64-linux-gnu-gcc.
# Usage: engine/build.sh [output dir], by default the app itself.
set -eu
OUT=${1:-$(dirname "$0")/../app/src/main}
mkdir -p "$OUT/assets/engine" "$OUT/jniLibs/arm64-v8a"
OUT=$(cd "$OUT" && pwd)
cd "$(dirname "$0")"
DOCKER_IMAGE=${DOCKER_IMAGE:-docker:29-dind}
mkdir -p build
(cd agent && CGO_ENABLED=0 GOOS=linux GOARCH=arm64 go build -trimpath -ldflags '-s -w' -o ../build/mxd-agent .)
aarch64-linux-gnu-gcc -O2 -Wall -Werror -shared -fPIC -nostdlib -ffreestanding -fvisibility=hidden -fno-stack-protector \
  -mno-outline-atomics -Wl,-soname,libsysvshm.so -Wl,-z,max-page-size=16384 -s -o build/libsysvshm.so shim/sysvshm.c
docker pull -q --platform linux/arm64 "$DOCKER_IMAGE" >/dev/null
# Changes whenever our files or the official Docker image change; the engine uses it to notice updates.
v=$( { find rootfs Dockerfile agent shim -type f | sort | xargs cat; docker image inspect -f '{{.Id}}' "$DOCKER_IMAGE"; } | sha256sum | cut -c1-12)
docker build --platform linux/arm64 ${BUILD_FLAGS:-} --build-arg DOCKER_IMAGE="$DOCKER_IMAGE" --build-arg MXD_VERSION="$v" -t mxd-system .
c=$(docker create --platform linux/arm64 mxd-system)
# ext4, because every Android kernel can open it. The files are unpacked inside a container, never on this machine.
docker export "$c" | docker run --rm -i --platform linux/arm64 -v "$OUT/assets/engine:/out" --entrypoint sh mxd-system -euc '
  mkdir /tmp/r; tar -x -C /tmp/r; mkdir -p /tmp/r/lower /tmp/r/data
  mb=$(( $(du -sm /tmp/r | cut -f1) * 112 / 100 + 24 ))
  rm -f /out/system.img
  mke2fs -q -t ext4 -b 4096 -L mxd-system -m 0 -O ^has_journal,^resize_inode -N $(( $(find /tmp/r | wc -l) + 200 )) -d /tmp/r /out/system.img ${mb}M'
docker rm "$c" >/dev/null
cp build/mxd-agent "$OUT/jniLibs/arm64-v8a/libmxd.so"
echo "$v" > "$OUT/assets/engine/version"
ls -l "$OUT/assets/engine" "$OUT/jniLibs/arm64-v8a"
