#!/usr/bin/env bash
# Downloads the newest APK built from main and installs it. Uses root when it is there.
set -euo pipefail
id=$(gh run list --workflow build.yml --branch main --status success --limit 1 --json databaseId --jq '.[0].databaseId')
[ -n "$id" ] || { echo "No finished build yet. See: gh run list"; exit 1; }
tmp=$(mktemp -d); trap 'rm -rf "$tmp"' EXIT
python "$(dirname "$0")/fetch-artifact.py" "$id" apk "$tmp/apk.zip"
unzip -q "$tmp/apk.zip" -d "$tmp"
apk="$tmp/mxd-engine.apk"
if command -v su >/dev/null && su -c true 2>/dev/null; then
  su -c "pm install -r -S $(stat -c %s "$apk")" < "$apk"
else
  mkdir -p ~/storage/downloads && cp "$apk" ~/storage/downloads/mxd-engine.apk
  echo "Saved to Downloads as mxd-engine.apk. Open it in your file manager to install."
fi
