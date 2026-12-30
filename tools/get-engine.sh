#!/usr/bin/env bash
# Puts the engine files in place for building an APK on this device.
# The engine itself is built on GitHub, because it needs Docker; this downloads the newest one.
set -euo pipefail
cd "$(dirname "$0")/.."
id=$(gh run list --workflow build.yml --branch main --status success --limit 1 --json databaseId --jq '.[0].databaseId')
[ -n "$id" ] || { echo "No finished GitHub build yet. Push first, then run this again."; exit 1; }
rm -f app/src/main/assets/engine/* app/src/main/jniLibs/arm64-v8a/*
gh run download "$id" -n engine-files -D app/src/main
