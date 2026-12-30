#!/bin/bash
# Boots the engine with software emulation, like the phone does, and runs every check.
# Usage: boot-and-test.sh DIR_WITH_kernel_AND_system.img
set -eu
engine=$(cd "$1" && pwd); here=$(cd "$(dirname "$0")" && pwd); work=$(mktemp -d); port=${PORT:-23751}
truncate -s 16G "$work/data.img"
printf '%s' "${CONFIG:-{\"token\":\"testtoken\"\}}" > "$work/config.img"; truncate -s 65536 "$work/config.img"
qemu-system-aarch64 -M virt,gic-version=3 -accel tcg,thread=multi,tb-size=256 -cpu cortex-a76 -smp 4 -m 1536 \
  -nodefaults -display none -no-reboot -kernel "$engine/kernel" \
  -append "console=ttyAMA0 root=/dev/vda ro rootfstype=squashfs init=/usr/lib/mxd/boot quiet loglevel=4 mitigations=off" \
  -drive if=none,id=sys,file="$engine/system.img",format=raw,readonly=on -device virtio-blk-pci,drive=sys \
  -drive if=none,id=data,file="$work/data.img",format=raw,discard=unmap -device virtio-blk-pci,drive=data \
  -drive if=none,id=cfg,file="$work/config.img",format=raw,readonly=on -device virtio-blk-pci,drive=cfg \
  -netdev user,id=n0,hostfwd=tcp:127.0.0.1:$port-:2375 -device virtio-net-pci,netdev=n0,romfile= \
  -device virtio-rng-pci -serial file:"$work/console.log" &
vm=$!
trap 'kill $vm 2>/dev/null; cat "$work/console.log"; rm -rf "$work"' EXIT
for i in $(seq 300); do
  kill -0 $vm || exit 1
  curl -s -m 5 --noproxy 127.0.0.1 -H "Authorization: Bearer testtoken" "http://127.0.0.1:$port/_engine/status" | grep -q '"ready":true' && break
  sleep 1
done
echo "Docker ready after about ${SECONDS}s"
python3 "$here/drive.py" "http://127.0.0.1:$port" testtoken
