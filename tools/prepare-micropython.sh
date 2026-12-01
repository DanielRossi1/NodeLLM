#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
task_root="$PWD"
source_path="${NODELLM_MICROPYTHON_SOURCE:-$task_root/.tools/micropython}"
[[ -d "$source_path" ]] || { echo 'Scarica MicroPython nel repository: git clone --depth 1 --branch v1.29.0 https://github.com/micropython/micropython.git .tools/micropython' >&2;exit 1; }
expected_commit=0fd6c573ea815774668bbb16b8e197c8822368b2
[[ $(git -C "$source_path" rev-parse HEAD) == "$expected_commit" ]] || { echo 'MicroPython source does not match the pinned release' >&2; exit 1; }
export TMPDIR="$task_root/build/tmp"
mkdir -p "$TMPDIR" "$task_root/build/micropython-embed"
cp native/python-config/mpconfigport.h build/micropython-embed/mpconfigport.h
make -C build/micropython-embed -f "$task_root/native/python-config/embed.mk" \
  MICROPYTHON_TOP="$source_path" NODE_PYTHON_CONFIG="$task_root/native/python-config" \
  BUILD="$task_root/build/micropython-embed/generated" PACKAGE_DIR="$task_root/build/micropython-embed/source"
# Modules outside py/ (JSON, re, random, binascii, heapq) and the re1.5 engine they include.
package_dir="$task_root/build/micropython-embed/source"
mapfile -t extmod_sources < "$task_root/native/python-config/extmod-modules.txt"
mkdir -p "$package_dir/extmod" "$package_dir/lib/re1.5"
for source in "${extmod_sources[@]}"; do cp "$source_path/extmod/$source" "$package_dir/extmod/"; done
cp "$source_path"/lib/re1.5/*.[ch] "$package_dir/lib/re1.5/"
# Source hooks for the sandbox: deadline checks inside the regex matcher and geometric string growth.
patch --batch --forward --silent -p1 -d "$package_dir" -i "$task_root/native/python-config/micropython-deadline.patch"
