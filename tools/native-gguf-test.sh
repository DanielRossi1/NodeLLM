#!/usr/bin/env bash
# Host test for native/streaming-gguf.cpp: compiles the pinned ggml-base sources (no backend registry, no device code)
# into build/native-tests/ggml-objs, then runs native/streaming-gguf-tests.cpp against them.
set -euo pipefail
cd "$(dirname "$0")/.."
ggml="$PWD/.tools/llama.cpp/ggml"
objs="$PWD/build/native-tests/ggml-objs"
mkdir -p "$objs/gen" build/native-tests
printf '#define GGML_VERSION "0.0.0"\n#define GGML_COMMIT "host"\n' > "$objs/gen/ggml-version.h"
inc=(-I"$ggml/include" -I"$ggml/src" -I"$objs/gen")
build_object() { # source, object name, compiler, standard
  local source="$ggml/src/$1" object="$objs/$2"
  if [[ ! -f "$object" || "$source" -nt "$object" ]]; then "$3" -std="$4" -O1 -c "${inc[@]}" "$source" -o "$object"; fi
}
build_object ggml.c ggml-c.o gcc gnu11
build_object ggml.cpp ggml-cpp.o g++ c++17
build_object ggml-quants.c ggml-quants.o gcc gnu11
build_object ggml-alloc.c ggml-alloc.o gcc gnu11
build_object ggml-backend.cpp ggml-backend.o g++ c++17
build_object ggml-backend-meta.cpp ggml-backend-meta.o g++ c++17
build_object ggml-opt.cpp ggml-opt.o g++ c++17
build_object ggml-threading.cpp ggml-threading.o g++ c++17
build_object gguf.cpp gguf.o g++ c++17
g++ -std=c++17 -Wall -Wextra -Werror -I native -I "$ggml/include" native/streaming-gguf-tests.cpp native/streaming-gguf.cpp \
  "$objs"/ggml-c.o "$objs"/ggml-cpp.o "$objs"/ggml-quants.o "$objs"/ggml-alloc.o "$objs"/ggml-backend.o \
  "$objs"/ggml-backend-meta.o "$objs"/ggml-opt.o "$objs"/ggml-threading.o "$objs"/gguf.o \
  -pthread -ldl -o build/native-tests/streaming-gguf
build/native-tests/streaming-gguf
