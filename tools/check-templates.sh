#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
export TMPDIR="$PWD/build/tmp"
mkdir -p "$TMPDIR"
cmake -S native/template-tests -B build/template-check \
  -DLLAMA_SOURCE_DIR="$(bash tools/llama-source.sh)" -DCMAKE_BUILD_TYPE=Release \
  -DCMAKE_MAKE_PROGRAM="$(command -v make)"
cmake --build build/template-check --parallel "${BUILD_JOBS:-4}"
python3 tools/template_checks.py
