#!/bin/bash
# Builds Google's own Android 16 kernel (6.12.38, like the Note 40's) for a virtual phone.
# Everything the engine cares about keeps Google's setting, so the same features are missing.
# Needs clang, lld, llvm, flex, bison, bc, libssl-dev, libelf-dev. Usage: kernel.sh OUTPUT_FILE
set -euo pipefail
out=$(realpath -m "$1"); work=${KERNEL_WORK:-$(mktemp -d)}; mkdir -p "$work/src" "$(dirname "$out")"
branch=android16-6.12-2025-09
curl -fsSL "https://codeload.github.com/aosp-mirror/kernel_common/tar.gz/refs/heads/$branch" | tar xz -C "$work/src" --strip-components=1
cd "$work/src"
mk() { make -s ARCH=arm64 LLVM=1 CROSS_COMPILE=aarch64-linux-gnu- "$@"; }
mk gki_defconfig
# Off: what a virtual phone has no use for and that takes long to build. On: its virtual hardware.
cat >> .config <<'C'
CONFIG_BT=n
CONFIG_DEBUG_INFO_NONE=y
CONFIG_DRM=n
CONFIG_KUNIT=n
CONFIG_MODULE_SIG=n
CONFIG_NFC=n
CONFIG_RUST=n
CONFIG_SOUND=n
CONFIG_USB_SUPPORT=n
CONFIG_WERROR=n
CONFIG_WLAN=n
CONFIG_DEVTMPFS=y
CONFIG_HW_RANDOM_VIRTIO=y
CONFIG_VIRTIO_BLK=y
CONFIG_VIRTIO_NET=y
CONFIG_VIRTIO_PCI=y
C
mk olddefconfig
for o in PID_NS USER_NS SYSVIPC POSIX_MQUEUE CGROUP_PIDS CGROUP_DEVICE NETFILTER_XT_MATCH_ADDRTYPE; do
  ! grep -q "^CONFIG_$o=y" .config || { echo "$o should be off"; exit 1; }
done
mk -j"$(nproc)" Image
cp arch/arm64/boot/Image "$out"
