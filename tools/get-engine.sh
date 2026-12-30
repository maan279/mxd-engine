#!/usr/bin/env bash
# Puts the engine and QEMU files in place for building an APK on this device.
# The engine itself is built on GitHub, because it needs Docker; this downloads the newest one.
set -euo pipefail
cd "$(dirname "$0")/.."
id=$(gh run list --workflow build.yml --branch main --status success --limit 1 --json databaseId --jq '.[0].databaseId')
[ -n "$id" ] || { echo "No finished GitHub build yet. Push first, then run this again."; exit 1; }
rm -rf app/src/main/assets/engine
gh run download "$id" -n engine-files -D app/src/main/assets/engine
python3 tools/fetch-qemu.py app/src/main/jniLibs/arm64-v8a
