#!/usr/bin/env bash
# Makes the app's private signing key and stores it in this repository's GitHub secrets.
# Run once, in Termux, inside the project folder. Needs: openjdk, gh (logged in).
set -euo pipefail
dir="$HOME/mxd-engine-keys"
if [ -e "$dir/release.jks" ]; then
  echo "Using the key already in $dir"
else
  mkdir -p "$dir"; chmod 700 "$dir"
  od -An -N24 -tx1 /dev/urandom | tr -d ' \n' > "$dir/password.txt"
  keytool -genkeypair -keystore "$dir/release.jks" -storetype PKCS12 -alias mxd -keyalg RSA -keysize 4096 \
    -validity 10000 -storepass "$(cat "$dir/password.txt")" -dname "CN=MXD Engine"
  chmod 600 "$dir"/*
fi
base64 "$dir/release.jks" | tr -d '\n' | gh secret set KEYSTORE_BASE64
gh secret set KEYSTORE_PASSWORD < "$dir/password.txt"
gh secret set KEY_PASSWORD < "$dir/password.txt"
printf mxd | gh secret set KEY_ALIAS
echo
keytool -list -v -keystore "$dir/release.jks" -storepass "$(cat "$dir/password.txt")" | grep SHA256: | head -1
echo "Done. Back up the folder $dir somewhere private."
echo "If you lose it, phones that have the app can't update it. Never put it in git or share it."
