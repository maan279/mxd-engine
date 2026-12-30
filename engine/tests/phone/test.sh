#!/bin/bash
# Starts the engine on Google's Android 16 kernel in a virtual phone and runs every check.
# Usage: test.sh KERNEL [APP_MAIN_DIR]. KEEP=1 leaves the phone running for other tests.
# NATIVE_EXTRA can add settings as JSON, such as a proxy: {"env":{"HTTPS_PROXY":"..."}}
set -eu
here=$(cd "$(dirname "$0")" && pwd); kernel=$(realpath "$1"); main=$(realpath "${2:-$here/../../../app/src/main}")
work=${WORK:-$(mktemp -d)}; mkdir -p "$work"; cd "$work"
# The test's phone listens on all addresses, because its own loopback can't be reached from here.
jq -n --argjson x "${NATIVE_EXTRA:-{\}}" '{token:"testtoken",dns:["10.0.2.3"],forward:"0.0.0.0:23750",share:true,stopWithStdin:true,fixUsers:true}+$x' > native.json
docker build -q --platform linux/arm64 -t mxd-phone "$here" >/dev/null
c=$(docker create --platform linux/arm64 mxd-phone)
docker export "$c" | docker run --rm -i --platform linux/arm64 -v "$work:/o" -v "$main:/e:ro" --entrypoint sh mxd-system -euc '
  mkdir /tmp/r; tar -x -C /tmp/r; rm -f /o/root.img /o/data.img; mke2fs -q -t ext4 -d /tmp/r /o/root.img 100M
  d=/tmp/d/mxd; mkdir -p $d; cp /e/assets/engine/system.img /o/native.json $d/; cp /e/jniLibs/arm64-v8a/libmxd.so $d/mxd-agent; chmod 755 $d/mxd-agent
  truncate -s 16G $d/data.img; mke2fs -q -t ext4 -d /tmp/d /o/data.img 12G
  chmod 666 /o/root.img /o/data.img # made by root here, opened by an ordinary user below'
docker rm "$c" >/dev/null
qemu-system-aarch64 -M virt,gic-version=3 -accel tcg,thread=multi,tb-size=512 -cpu cortex-a76 -smp 4 -m 3072 \
  -nodefaults -display none -no-reboot -kernel "$kernel" \
  -append "console=ttyAMA0 root=/dev/vda rw init=/mxd-init quiet loglevel=4 mitigations=off" \
  -drive if=none,id=r,file=root.img,format=raw,cache=unsafe -device virtio-blk-pci,drive=r \
  -drive if=none,id=d,file=data.img,format=raw,cache=unsafe -device virtio-blk-pci,drive=d \
  -netdev user,id=n0,hostfwd=tcp:127.0.0.1:23750-:23750,hostfwd=tcp:127.0.0.1:2222-:2222,hostfwd=tcp:127.0.0.1:28088-:8088 \
  -device virtio-net-pci,netdev=n0,romfile= -device virtio-rng-pci -serial file:console.log &
vm=$!
[ -n "${KEEP:-}" ] || trap 'kill $vm; cat console.log; rm -rf "$work"' EXIT
phone() { python3 "$here/shell.py" "$@"; }
for i in $(seq 90); do kill -0 $vm; grep -q "phone up" console.log 2>/dev/null && break; sleep 1; done
phone 'cd /data/mxd; (sleep 100000 | ./mxd-agent native start /data/mxd >engine.log 2>&1) </dev/null >/dev/null 2>&1 &'
for i in $(seq 180); do
  curl -s -m 5 --noproxy 127.0.0.1 -H "Authorization: Bearer testtoken" http://127.0.0.1:23750/_engine/status | grep -q '"ready":true' && break
  sleep 1
done
phone 'cat /data/mxd/engine.log'
echo "Docker ready after about ${SECONDS}s"
[ -z "${KEEP:-}" ] || { echo "phone pid $vm, files in $work"; exit 0; }
python3 "$here/../drive.py" http://127.0.0.1:23750 testtoken
# It still answers after all that, and a stop leaves nothing on the phone.
curl -sf -m 20 --noproxy 127.0.0.1 -H "Authorization: Bearer testtoken" http://127.0.0.1:23750/_engine/status; echo
phone '/data/mxd/mxd-agent native stop /data/mxd'
left=$(phone "$(cat "$here/left.sh")"); echo "$left"; [ "$left" = "left-over check done" ]
