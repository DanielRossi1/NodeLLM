#!/usr/bin/env bash
# Re-signs the built APK with the release keystore from CI secrets, or keeps the build-time signature when none is set.
# Usage: sign-apk.sh INPUT.apk OUTPUT.apk
# Env: ANDROID_HOME (provides build-tools 35.0.0); optional KEYSTORE_BASE64 (PKCS#12 keystore, base64),
#      KEYSTORE_PASSWORD, KEY_ALIAS, KEY_PASSWORD. Secrets are passed to apksigner by env: name, never on the command line.
set -euo pipefail
cd "$(dirname "$0")/../.."
source tools/ci/lib.sh
input="$1"; output="$2"
build_tools="${ANDROID_HOME:?ANDROID_HOME must point to the Android SDK}/build-tools/35.0.0"
[[ -x "$build_tools/apksigner" && -x "$build_tools/zipalign" ]] || { echo "build-tools 35.0.0 missing in $build_tools" >&2; exit 1; }
if [[ -z "${KEYSTORE_BASE64:-}" ]]; then
  echo "No release secrets: keeping the build-time signature (not a release key)."
  cp -f "$input" "$output"
else
  for name in KEYSTORE_PASSWORD KEY_ALIAS KEY_PASSWORD; do
    [[ -n "${!name:-}" ]] || { echo "Secret $name is missing" >&2; exit 1; }
  done
  work=$(mktemp -d "$PWD/build/tmp/sign-XXXXXX")
  trap 'rm -rf "$work"' EXIT
  printf '%s' "$KEYSTORE_BASE64" | base64 --decode > "$work/release.keystore"
  export KEYSTORE_PASSWORD KEY_PASSWORD
  "$build_tools/apksigner" sign --ks "$work/release.keystore" --ks-key-alias "$KEY_ALIAS" \
    --ks-pass env:KEYSTORE_PASSWORD --key-pass env:KEY_PASSWORD --out "$output" "$input"
  echo "Signed with the release keystore from secrets."
fi
"$build_tools/apksigner" verify --print-certs "$output" | sed -n '1,2p'
"$build_tools/zipalign" -c -P 16 4 "$output"
echo "Alignment check passed (4-byte, 16 KB page option)."
