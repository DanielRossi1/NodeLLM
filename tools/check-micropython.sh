#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
bash tools/prepare-micropython.sh
micro_source="$PWD/build/micropython-embed/source"
mapfile -t micro_core < <(find "$micro_source/py" "$micro_source/extmod" -name '*.c' | sort)
cc -std=gnu99 -D_POSIX_C_SOURCE=200809L -DNDEBUG -O2 -Wall -I native/python-config -I "$micro_source" \
  "${micro_core[@]}" "$micro_source/shared/runtime/gchelper_generic.c" native/python-runtime.c native/python-modules.c native/python-test-mode.c native/python-failure.c native/python-unittest.c \
  native/python-host-test.c native/python-script-host-test.c -lm -o build/micropython-embed/host-check
build/micropython-embed/host-check native/python-tests/*.py
