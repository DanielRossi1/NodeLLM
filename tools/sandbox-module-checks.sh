#!/usr/bin/env bash
# Host checks of the project-module support in the QuickJS and Lua sandboxes (Work path runs). Python: tools/check-micropython.sh.
set -euo pipefail
cd "$(dirname "$0")/.."
out=build/native-tests/sandbox-modules
mkdir -p "$out"
quickjs=.tools/quickjs-2026-06-04
qjs_objects=()
for file in quickjs dtoa libregexp libunicode cutils; do
  cc -std=gnu11 -c -w -D_GNU_SOURCE '-DCONFIG_VERSION="2026-06-04"' -I "$quickjs" "$quickjs/$file.c" -o "$out/qjs-$file.o"
  qjs_objects+=("$out/qjs-$file.o")
done
g++ -std=c++17 -Wall -Wextra -Werror -Wno-unused-parameter -I native -I "$quickjs" -D_GNU_SOURCE '-DCONFIG_VERSION="2026-06-04"' \
  native/js-sandbox.cpp native/js-modules.cpp native/js-sandbox-tests.cpp "${qjs_objects[@]}" -lm -o "$out/js-sandbox-tests"
"$out/js-sandbox-tests"
lua_core="lapi lauxlib lbaselib lcode lcorolib lctype ldblib ldebug ldo ldump lfunc lgc linit liolib llex lmathlib lmem loadlib lobject lopcodes loslib lparser lstate lstring lstrlib ltable ltablib ltm lundump lutf8lib lvm lzio"
lua_objects=()
for file in $lua_core; do
  cc -std=gnu99 -c -w -I native/third_party/lua "native/third_party/lua/$file.c" -o "$out/lua-$file.o"
  lua_objects+=("$out/lua-$file.o")
done
for file in lua-runtime lua-io lua-libs lua-modules lua-host-test; do
  cc -std=gnu99 -Wall -Wextra -Werror -I native -I native/third_party/lua -c "native/$file.c" -o "$out/$file.o"
  lua_objects+=("$out/$file.o")
done
cc "${lua_objects[@]}" -lm -o "$out/lua-host-test"
"$out/lua-host-test"
