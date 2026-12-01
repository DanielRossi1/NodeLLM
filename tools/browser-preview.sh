#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
root="$PWD"
export TMPDIR="$root/build/tmp"
mkdir -p "$TMPDIR"
url="${1:-}"
if [[ -z "$url" ]]; then url=$(cat build/dev-address); fi
for variant in desktop dark mobile; do
  profile="$root/build/browser-$variant"
  mkdir -p "$profile"
  mode=0
  size=1440,1000
  if [[ "$variant" == dark ]]; then mode=1; fi
  if [[ "$variant" == mobile ]]; then size=390,844; fi
  printf 'user_pref("ui.systemUsesDarkTheme", %s);\n' "$mode" > "$profile/user.js"
  timeout 35 firefox --headless --no-remote --profile "$profile" \
    --window-size "$size" --screenshot "$root/build/ui-$variant.png" "$url"
done
