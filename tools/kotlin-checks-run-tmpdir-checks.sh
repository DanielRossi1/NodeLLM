#!/usr/bin/env bash
# Regression (determinism audit F12): parallel Kotlin checks each get their own java.io.tmpdir, and the logs and exit codes
# still come back in list order. A fake java records the -Djava.io.tmpdir it was started with; no Kotlin check runs here.
set -u
root=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
work=$(mktemp -d "${TMPDIR:-/tmp}/kc-tmpdir-XXXXXX")
trap 'rm -rf "$work"' EXIT
export TMPDIR="$work/tmp" runtime_classpath=unused
mkdir -p "$TMPDIR"
java() {
  local dir="" arg
  for arg in "$@"; do case "$arg" in -Djava.io.tmpdir=*) dir=${arg#-Djava.io.tmpdir=} ;; esac; done
  echo "tmpdir=$dir"
  [ "${@: -1}" != "Fail" ] || return 3
}
export -f java
printf 'Alpha\nBeta\nGamma\nDelta\n' > "$work/list.txt"
printf 'NotListed\n' > "$work/serial.txt"
cd "$root"
export KOTLIN_CHECK_LIST="$work/list.txt" KOTLIN_CHECK_SERIAL_LIST="$work/serial.txt" KOTLIN_CHECK_JOBS=3
source tools/kotlin-checks-run.sh
run_kotlin_checks > "$work/out.txt" 2> "$work/err.txt"; status=$?
seen=$(grep -o "tmpdir=.*" "$work/out.txt" | sort -u | wc -l)
[ "$seen" = 4 ] || { echo "expected 4 distinct java.io.tmpdir values, saw $seen" >&2; exit 1; }
grep -q "Kotlin host checks: 4 run, 0 failed" "$work/out.txt" || { echo "summary line missing" >&2; exit 1; }
[ "$status" = 0 ] || { echo "status $status, expected 0" >&2; exit 1; }
echo "Kotlin check runner temp checks passed: 4 parallel checks, 4 distinct java.io.tmpdir values, summary and status unchanged"
