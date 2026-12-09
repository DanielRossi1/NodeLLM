#!/usr/bin/env bash
# Prints the llama.cpp source directory for native builds. Without patches it is the pinned
# checkout; with native/patches/*.patch it is a patched copy in build/, never the pinned source.
set -euo pipefail
# Patch order is the glob order: pin the locale so it never depends on the caller (overhead- before overhead2-).
export LC_ALL=C
cd "$(dirname "$0")/.."
pinned="${NODELLM_LLAMA_SOURCE:-$PWD/.tools/llama.cpp}"
shopt -s nullglob
patches=(native/patches/*.patch)
if (( ${#patches[@]} == 0 )); then echo "$pinned"; exit 0; fi
# Bump the recipe version when the way patches are applied changes (flags, order), so stale trees are rebuilt.
recipe="llama-source-recipe-2"
stamp=$( { echo "$recipe"; sha256sum .tools/manifest.json; sha256sum "${patches[@]}"; } | sha256sum | cut -c1-32)
patched="$PWD/build/llama-patched"
if [[ "$(cat "$patched/.nodellm-stamp" 2>/dev/null)" != "$stamp" ]]; then
  rm -rf "$patched.partial"
  mkdir -p "$patched.partial"
  tar -C "$pinned" --exclude=./.git --exclude=./models -cf - . | tar -C "$patched.partial" -xf -
  for patch in "${patches[@]}"; do
    patch -p1 -F0 --forward --batch --silent -d "$patched.partial" < "$patch" >&2 || { echo "Patch non applicabile: $patch" >&2; exit 1; }
  done
  echo "$stamp" > "$patched.partial/.nodellm-stamp"
  rm -rf "$patched"; mv "$patched.partial" "$patched"
fi
echo "$patched"
