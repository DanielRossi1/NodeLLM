#!/usr/bin/env bash
# Runs the Kotlin host checks listed in tools/kotlin-checks.txt. Sourced by tools/check.sh after compile_workspace;
# needs $runtime_classpath and $TMPDIR. Each check still runs in its own JVM with its own exit status.
# Checks run KOTLIN_CHECK_JOBS at a time (default: half the CPUs). Checks listed in tools/kotlin-checks-serial.txt
# assert on wall-clock time and run alone afterwards. KOTLIN_CHECK_JOBS=1 reproduces the former strictly serial loop.
# Logs print in list order. The returned status is that of the first failing check in list order, so the
# CHECK_EXIT value matches the serial loop for the same failures. Unlike that loop, every check runs before the failure.
_kotlin_check_one() { # <list index> <main class>: the log and the exit status go to $KC_DIR; temp files get a per-check subdirectory
  local rc=0 tmp="$KC_DIR/tmp/$1"
  mkdir -p "$tmp"
  java -Djava.io.tmpdir="$tmp" -cp "$runtime_classpath" "$2" < /dev/null > "$KC_DIR/logs/$2" 2>&1 || rc=$?
  echo "$rc" > "$KC_DIR/rc/$1"
}

# Splits the numbered checks ("<index> <main class>" in <dir>/all) into <dir>/parallel and <dir>/serial by the class
# names in <serial list>. Matches on FILENAME, not NR == FNR: that idiom treats every line of the list as part of the
# serial file when the serial file is empty, which put all checks in neither group.
_kotlin_check_partition() { # <list> <serial list> <dir>
  local list=$1 serial_list=$2 dir=$3
  [ -r "$serial_list" ] || { echo "Kotlin serial check list is not readable: $serial_list" >&2; return 1; }
  grep -v '^[[:space:]]*$' "$list" | awk '{ print NR, $1 }' > "$dir/all"
  awk 'FILENAME == ARGV[1] { serial[$1] = 1; next } !($2 in serial)' "$serial_list" "$dir/all" > "$dir/parallel"
  awk 'FILENAME == ARGV[1] { serial[$1] = 1; next } ($2 in serial)' "$serial_list" "$dir/all" > "$dir/serial"
}

run_kotlin_checks() {
  local list=${KOTLIN_CHECK_LIST:-tools/kotlin-checks.txt} serial_list=${KOTLIN_CHECK_SERIAL_LIST:-tools/kotlin-checks-serial.txt}
  local jobs=${KOTLIN_CHECK_JOBS:-$(( $(nproc) / 2 ))} index class rc status=0 failed=0 count=0
  (( jobs >= 1 )) || jobs=1
  local dir; dir=$(mktemp -d "$TMPDIR/kotlin-checks-XXXXXX"); mkdir -p "$dir/rc" "$dir/logs" "$dir/tmp"
  export runtime_classpath TMPDIR KC_DIR="$dir"
  export -f _kotlin_check_one
  _kotlin_check_partition "$list" "$serial_list" "$dir" || { rm -rf "$dir"; return 1; }
  xargs -r -P "$jobs" -L 1 bash -c '_kotlin_check_one "$@"' _ < "$dir/parallel"
  while read -r index class; do _kotlin_check_one "$index" "$class"; done < "$dir/serial"
  while read -r index class; do
    count=$((count + 1))
    cat "$dir/logs/$class" 2>/dev/null || echo "no log for $class"
    rc=$(cat "$dir/rc/$index" 2>/dev/null || echo 1)
    if [ "$rc" != 0 ]; then
      failed=$((failed + 1)); [ "$status" != 0 ] || status=$rc
      echo "KOTLIN_CHECK_FAILED $class exit=$rc" >&2
    fi
  done < "$dir/all"
  echo "Kotlin host checks: $count run, $failed failed, $jobs parallel jobs, ${SECONDS}s"
  if [ "$status" = 0 ]; then rm -rf "$dir"; else echo "Kotlin check logs kept in $dir" >&2; fi
  return "$status"
}
