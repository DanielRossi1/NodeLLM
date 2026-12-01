#!/usr/bin/env bash
# Usage: tools/build-android.sh [release] [gradle tasks...]
#   default: native libraries, then gradle assembleDebug plus the given tasks, then the JNI symbol check.
#   release: native libraries, then gradle assembleRelease plus the given tasks, then release APK checks.
#            Needs release signing (docs/build-ci.md) or -Pnodellm.allowUnsignedRelease=true.
set -euo pipefail
cd "$(dirname "$0")/.."
trap 'echo "BUILD_EXIT=$?"' EXIT
source tools/repo-jdk.sh
export ANDROID_HOME="${NODELLM_ANDROID_SDK:-$PWD/.tools/android-sdk}"
export ANDROID_USER_HOME="$PWD/.tools/android-user"
export GRADLE_USER_HOME="$PWD/.gradle-home"
export TMPDIR="$PWD/build/tmp"
mkdir -p "$TMPDIR" "$ANDROID_USER_HOME" build/java-prefs
mode=debug
if [[ "${1:-}" == release ]]; then mode=release; shift; fi
if [[ ! -f .tools/debug.keystore ]]; then
  "$JAVA_HOME/bin/keytool" -genkeypair -keystore .tools/debug.keystore \
    -storepass android -keypass android -alias androiddebugkey -keyalg RSA \
    -keysize 2048 -validity 10000 -dname 'CN=NodeLLM Debug,O=Development,C=IT'
fi
bash tools/build-native.sh
# Release checks: the APK is signed (or unsigned by opt-in), aligned for 16 KB pages, its native libraries have no
# debug sections, and the JNI symbols of the release APK's own libraries are exported.
release_apk_checks() {
  local apk=android/app/build/outputs/apk/release/app-release.apk
  [[ -f "$apk" ]] || apk=android/app/build/outputs/apk/release/app-release-unsigned.apk
  [[ -f "$apk" ]] || { echo "release APK not found under android/app/build/outputs/apk/release" >&2; return 1; }
  local libs=build/release-check/lib/arm64-v8a build_tools="$ANDROID_HOME/build-tools/35.0.0"
  rm -rf build/release-check && mkdir -p "$libs"
  python3 -I -c 'import sys, zipfile
archive = zipfile.ZipFile(sys.argv[1])
for name in archive.namelist():
    if name.startswith("lib/arm64-v8a/"): archive.extract(name, sys.argv[2])' "$apk" build/release-check
  local ndk_version readelf
  ndk_version=$(python3 -I -c 'import json; print(json.load(open(".tools/manifest.json"))["ndk"]["version"])')
  readelf="${NODELLM_NDK_HOME:-$PWD/.tools/android-sdk/ndk/$ndk_version}/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-readelf"
  local lib sections
  for lib in "$libs"/*.so; do
    sections=$("$readelf" -S --wide "$lib")
    if grep -q '\.debug_' <<<"$sections"; then echo "release library keeps debug sections: $lib" >&2; return 1; fi
  done
  if [[ -x "$build_tools/zipalign" ]]; then "$build_tools/zipalign" -c -P 16 4 "$apk"; fi
  if [[ -x "$build_tools/apksigner" ]] && ! [[ "$apk" == *unsigned.apk ]]; then
    "$build_tools/apksigner" verify --print-certs "$apk" | sed -n '1,2p'
  fi
  python3 -I tools/jni_symbol_check.py --classes android/app/build/tmp/kotlin-classes/release --libs "$libs"
  echo "Release APK: $apk"
  echo "  bytes=$(stat -c %s "$apk") sha256=$(sha256sum "$apk" | cut -d' ' -f1)"
  stat -c '  native %s bytes %n' "$libs"/*.so
}
GRADLE="${NODELLM_GRADLE:-$PWD/.tools/gradle/bin/gradle}"
GRADLE_ARGS=(--project-dir android --no-daemon -Djava.io.tmpdir="$TMPDIR" -Djava.util.prefs.userRoot="$PWD/build/java-prefs")
if [[ "$mode" == release ]]; then
  "$GRADLE" "${GRADLE_ARGS[@]}" assembleRelease "$@"
  release_apk_checks
  exit 0
fi
"$GRADLE" "${GRADLE_ARGS[@]}" assembleDebug "$@"
# Compiled classes are needed: the check compares javap native methods with the exported libnodellm*.so symbols.
python3 -I tools/jni_symbol_check.py
