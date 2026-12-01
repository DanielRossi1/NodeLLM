#!/usr/bin/env bash
# Phone guard: a fresh, verified app-data backup must pass before any mutation on the phone.
# Usage: bash tools/phone-guard.sh && <mutation>   (exit 0 only when the backup and its --check both pass)
set -uo pipefail
TOOLS="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(cd "$TOOLS/.." && pwd)"

fail() {
  echo "PHONE GUARD FAILED — DO NOT MUTATE: $1" >&2
  exit 1
}

out="$(python3 -I "$TOOLS/app-backup.py")"
rc=$?
if [ "$rc" -ne 0 ]; then
  printf '%s\n' "$out" >&2
  fail "backup exit $rc"
fi
rel="$(printf '%s' "$out" | python3 -I -c 'import json,sys; print(json.load(sys.stdin)["backup"])' 2>/dev/null)"
[ -n "$rel" ] || fail "backup output unreadable"
dir="$ROOT/$rel"

check="$(python3 -I "$TOOLS/app-backup.py" --check "$dir" --max-age 600)"
rc=$?
if [ "$rc" -ne 0 ]; then
  printf '%s\n' "$check" >&2
  fail "check exit $rc for $dir"
fi
printf 'PHONE GUARD OK: %s\n' "$dir"
