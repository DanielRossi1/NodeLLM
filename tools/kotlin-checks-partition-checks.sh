#!/usr/bin/env bash
# Regression: the Kotlin check partition puts every check in the parallel group when the serial list is empty (the old
# NR == FNR awk idiom put none in either group), splits non-empty lists correctly, and the full runner still runs all
# checks with an empty serial list. A fake java runs no Kotlin check.
set -u
root=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
work=$(mktemp -d "${TMPDIR:-/tmp}/kc-partition-XXXXXX")
trap 'rm -rf "$work"' EXIT
fail() { echo "kotlin-checks-partition: $*" >&2; exit 1; }
source "$root/tools/kotlin-checks-run.sh"

printf 'Alpha\nBeta\n\nGamma\nDelta\n' > "$work/list.txt"
mkdir "$work/p1"
: > "$work/empty.txt"
_kotlin_check_partition "$work/list.txt" "$work/empty.txt" "$work/p1" || fail "partition failed with empty serial list"
[ "$(cat "$work/p1/parallel")" = "$(printf '1 Alpha\n2 Beta\n3 Gamma\n4 Delta')" ] || fail "empty serial list: parallel group wrong: $(cat "$work/p1/parallel")"
[ ! -s "$work/p1/serial" ] || fail "empty serial list: serial group should be empty"

printf 'Beta\nNotListed\n' > "$work/serial.txt"
mkdir "$work/p2"
_kotlin_check_partition "$work/list.txt" "$work/serial.txt" "$work/p2" || fail "partition failed with non-empty serial list"
[ "$(cat "$work/p2/parallel")" = "$(printf '1 Alpha\n3 Gamma\n4 Delta')" ] || fail "non-empty: parallel group wrong: $(cat "$work/p2/parallel")"
[ "$(cat "$work/p2/serial")" = "2 Beta" ] || fail "non-empty: serial group wrong: $(cat "$work/p2/serial")"

if _kotlin_check_partition "$work/list.txt" "$work/missing.txt" "$work/p2" 2>/dev/null; then
  fail "missing serial list must be an error"
fi

java() { echo "ran ${*: -1}"; }
export -f java
export TMPDIR="$work/tmp" runtime_classpath=unused KOTLIN_CHECK_JOBS=2
mkdir -p "$TMPDIR"
export KOTLIN_CHECK_LIST="$work/list.txt" KOTLIN_CHECK_SERIAL_LIST="$work/empty.txt"
run_kotlin_checks > "$work/out.txt" 2> "$work/err.txt" || fail "runner failed with empty serial list: $(cat "$work/err.txt")"
grep -q "Kotlin host checks: 4 run, 0 failed" "$work/out.txt" || fail "runner summary wrong: $(tail -1 "$work/out.txt")"
for c in Alpha Beta Gamma Delta; do grep -q "ran $c" "$work/out.txt" || fail "check $c did not run"; done
echo "Kotlin check partition checks passed: empty serial list gives 4 parallel checks, non-empty split is correct, missing list fails"
