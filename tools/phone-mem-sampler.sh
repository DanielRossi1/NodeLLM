#!/usr/bin/env bash
# Read-only memory watcher for one USB-attached Android phone (procedure: docs/measurement-rig.md).
#   tools/phone-mem-sampler.sh watch <out-dir>   creates <out-dir> and streams into it until Ctrl-C or the phone drops
# Files in <out-dir>:
#   samples.tsv        one row per sample: device epoch, /proc/meminfo (kB), /proc/vmstat counters (cumulative)
#   procs.tsv          the 12 largest processes by VmRSS per sample, one row per process (with RssAnon/File/Shmem)
#   device-stream.txt  the raw stream from the phone, as received (written as it arrives, so it survives a panic)
#   logcat.log         adb logcat -b all -v epoch
#   kernel.log         adb shell dmesg -w, only when the phone lets the shell read dmesg without root
# Env: ADB (adb binary), SAMPLE_INTERVAL (s, default 1), SAMPLE_COUNT (0 = until stopped),
#      DUMPSYS_EVERY (0 = off; N = opt-in `dumpsys meminfo` every N samples, slow), PROC_ROOT (default /proc).
# One `adb shell` carries the whole loop; the phone only runs read-only commands (no root, no -c, no writes).
set -euo pipefail

ADB=${ADB:-adb}
INTERVAL=${SAMPLE_INTERVAL:-1}
COUNT=${SAMPLE_COUNT:-0}
DUMPSYS_EVERY=${DUMPSYS_EVERY:-0}
PROC_ROOT=${PROC_ROOT:-/proc}
BG_PIDS=()

die() { echo "phone-mem-sampler: $*" >&2; exit 1; }

validate() {
  [[ $INTERVAL =~ ^[0-9]+$ && $COUNT =~ ^[0-9]+$ && $DUMPSYS_EVERY =~ ^[0-9]+$ ]] \
    || die "SAMPLE_INTERVAL, SAMPLE_COUNT and DUMPSYS_EVERY must be whole numbers"
  [[ $PROC_ROOT =~ ^/[A-Za-z0-9_./-]+$ ]] || die "PROC_ROOT must be an absolute path without spaces or quotes"
}

discover_device() {
  command -v "$ADB" >/dev/null 2>&1 || die "adb not found on PATH (set ADB=/path/to/adb)"
  local serials count
  serials=$("$ADB" devices | awk 'NR > 1 && NF == 2 && $2 == "device" { print $1 }')
  count=$(printf '%s' "$serials" | grep -c . || true)
  [ "$count" = 1 ] || die "expected exactly one device in the 'device' state, found $count; connect the phone and authorize USB debugging"
  printf '%s\n' "$serials"
}

# Runs on the phone as ONE command line. Each sample is written with echo as soon as it is read, so nothing
# is buffered. Output tags: T epoch | M key kB | V counter value | P pid name VmRSS RssAnon RssFile RssShmem | E end.
# Per sample only builtins plus date, sort, head and sleep run; /proc/<pid>/status is read with the shell's `read`.
DEVICE_LOOP_HEAD='n=0; while :; do n=$((n + 1)); echo "T $(date +%s)"; '
DEVICE_LOOP_MEM='while IFS= read -r l; do case $l in MemFree:*|MemAvailable:*|Cached:*|Shmem:*|AnonPages:*|Mapped:*|SReclaimable:*|SUnreclaim:*|KernelStack:*|PageTables:*|SwapFree:*|Unevictable:*|Dirty:*|Writeback:*) set -- $l; echo "M ${1%:} $2" ;; esac; done < "$proc/meminfo"; '
DEVICE_LOOP_VM='while IFS= read -r l; do case $l in pswpout\ *|pgscan_direct\ *|pgsteal_direct\ *|allocstall*\ *|pgmajfault\ *|workingset_refault*\ *) set -- $l; echo "V $1 $2" ;; esac; done < "$proc/vmstat"; '
DEVICE_LOOP_PROCS='for d in "$proc"/[0-9]*; do [ -r "$d/status" ] || continue; name=; rss=; anon=; file=; shmem=; while IFS= read -r l; do case $l in Name:*) set -- $l; name=$2 ;; VmRSS:*) set -- $l; rss=$2 ;; RssAnon:*) set -- $l; anon=$2 ;; RssFile:*) set -- $l; file=$2 ;; RssShmem:*) set -- $l; shmem=$2; break ;; esac; done < "$d/status" 2>/dev/null; [ -n "$rss" ] && echo "$rss ${d##*/} ${name:-?} ${anon:--} ${file:--} ${shmem:--}"; done | sort -rn | head -n 12 | while read -r rss pid pname anon file shmem; do echo "P $pid $pname $rss $anon $file $shmem"; done; '
DEVICE_LOOP_TAIL='echo E; if [ "$every" -gt 0 ] && [ $((n % every)) -eq 0 ]; then echo D-BEGIN; dumpsys meminfo 2>&1; echo D-END; fi; if [ "$max" -gt 0 ] && [ "$n" -ge "$max" ]; then break; fi; sleep "$interval"; done'
DEVICE_LOOP="$DEVICE_LOOP_HEAD$DEVICE_LOOP_MEM$DEVICE_LOOP_VM$DEVICE_LOOP_PROCS$DEVICE_LOOP_TAIL"

device_script() {
  printf "proc='%s'; max=%s; every=%s; interval=%s; %s" "$PROC_ROOT" "$COUNT" "$DUMPSYS_EVERY" "$INTERVAL" "$DEVICE_LOOP"
}

# Host side: reads the phone stream on stdin and appends one row per sample as it completes (fflush each row).
ROW_AWK='
BEGIN {
  OFS = "\t"
  nmem = split("MemFree MemAvailable Cached Shmem AnonPages Mapped SReclaimable SUnreclaim KernelStack PageTables SwapFree Unevictable Dirty Writeback", mk, " ")
  print "device_epoch_s\trank\tpid\tname\tVmRSS_kB\tRssAnon_kB\tRssFile_kB\tRssShmem_kB" > pfile
}
/^D-BEGIN$/ { dump = 1; next }
dump { if ($0 == "D-END") dump = 0; next }
/^T / { epoch = $2; rank = 0; delete mem; delete vm; next }
/^M / { mem[$2] = $3; next }
/^V / { if (!($2 in seen)) { seen[$2] = 1; vorder[++nvorder] = $2 } vm[$2] = $3; next }
/^P / { rank++; print epoch, rank, $2, $3, $4, $5, $6, $7 > pfile; fflush(pfile); next }
/^E$/ {
  if (!hdr) {
    line = "device_epoch_s"
    for (i = 1; i <= nmem; i++) line = line OFS mk[i] "_kB"
    for (i = 1; i <= nvorder; i++) line = line OFS vorder[i]
    print line > sfile; hdr = 1
  }
  line = epoch
  for (i = 1; i <= nmem; i++) line = line OFS (mk[i] in mem ? mem[mk[i]] : "-")
  for (i = 1; i <= nvorder; i++) line = line OFS (vorder[i] in vm ? vm[vorder[i]] : "-")
  print line > sfile; fflush(sfile)
}
'

cleanup() {
  local pid
  for pid in ${BG_PIDS[@]+"${BG_PIDS[@]}"}; do kill "$pid" 2>/dev/null || true; done
  wait 2>/dev/null || true
}

kernel_log_readable() {
  local probe
  probe=$("$ADB" -s "$1" shell 'dmesg >/dev/null 2>&1 && echo DMESG_READABLE || echo DMESG_UNREADABLE' 2>/dev/null || true)
  [[ $probe == *DMESG_READABLE* ]]
}

watch() {
  local out=$1 serial rc=0
  [ ! -e "$out" ] || die "refusing to overwrite $out"
  serial=$(discover_device)
  mkdir "$out"
  trap cleanup EXIT
  trap 'exit 130' INT TERM
  "$ADB" -s "$serial" logcat -b all -v epoch > "$out/logcat.log" &
  BG_PIDS+=($!)
  if kernel_log_readable "$serial"; then
    "$ADB" -s "$serial" shell 'dmesg -w' > "$out/kernel.log" &
    BG_PIDS+=($!)
  else
    echo "phone-mem-sampler: kernel log not readable without root; kernel.log not written" >&2
  fi
  "$ADB" -s "$serial" shell "$(device_script)" \
    | tee "$out/device-stream.txt" \
    | awk -v sfile="$out/samples.tsv" -v pfile="$out/procs.tsv" "$ROW_AWK" || rc=$?
  echo "phone-mem-sampler: stream ended (exit $rc); files in $out" >&2
  exit "$rc"
}

case "${1:-}" in
  watch) [ $# -eq 2 ] || die "usage: $0 watch <out-dir>"; validate; watch "$2" ;;
  *) die "usage: $0 watch <out-dir>   (env: SAMPLE_INTERVAL, SAMPLE_COUNT, DUMPSYS_EVERY, ADB)" ;;
esac
