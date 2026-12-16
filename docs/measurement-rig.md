# Measurement rig: profiler, benches and metrics

How to measure the phone reproducibly before comparing any decode, prefill or storage change. Each item below
is one of: compiled, verified on host, verified on the phone (the phone rows name the measured device and date).
Numbers are in `docs/decode-speed.md` and the run reports, not here.

## What is recorded, and where

| Requirement (AGENTS.md, Performance) | Source on the phone | Field in `llm-profiler` JSON |
| --- | --- | --- |
| Warm-up iterations | full-length warm-up at the measured shape, not recorded | `timings.warmup_ms` |
| Median, P90, P99 | `prof::summarize` (linear percentile) | `prefill.tokens_per_s.p50/p90/p99`, `decode.latency_ms.*` |
| Throughput | prefill tokens/s and decode tokens/s per token and overall | `prefill.tokens_per_s`, `decode.tokens_per_s_overall` |
| Peak memory | RSS and PSS sampled in the background | `phases[].metrics.VmRSS_kb.max`, `Pss_kb.max` (kB; absent when unread) |
| CPU utilisation | utime+stime ticks, percent of one core | `phases[].metrics.cpu_pct_of_one_core.mean` |
| GPU utilisation | KGSL `gpubusy` deltas, when readable | `phases[].metrics.gpu_busy_pct`; listed in `unavailable` otherwise |
| Thermal state | Android thermal status and battery temperature (`dumpsys`) | `thermal_gate.start/end`, thermal zones |
| Power | battery current x voltage, when readable | `metrics.batt_power_w`; `unavailable` lists unreadable battery nodes |
| Thread count, context, shape | command-line arguments as run | `args` (`threads`, `ctx`, `prompt`, `gen`, `reps`) |
| Runtime version | llama.cpp is the pinned commit under `.tools/llama.cpp`; the JSON records `system_info` only | **gap**: the commit is written by hand in the run report |

Blocks that the phone cannot read are reported as `unavailable`, never as zero.

## Host checks

`tools/check-native.sh` (run by `tools/check.sh`) compiles and runs `tools/llm-profiler/selftest.cpp` with
`-Werror`: percentiles, JSON escaping, thermal parsers, the gate rule and the KGSL helpers. `tools/eval/stats_util_checks.py`
checks the percentile rule shared with the benches and the atomic report writer. `native/storage-bench.cpp` is built
by `tools/streaming-host-tests.sh`.

## Build for the phone

```
bash tools/llm-profiler/build.sh build/gpu-bench/cpu/bin build/llm-profiler/cpu   # links libllama/libggml
```

ggml loads `libggml-*.so` from the executable's directory, not from `LD_LIBRARY_PATH`. Push the binary and the
backend libraries together, then run with the explicit context:

```
flock build/gpu-bench/phone.lock adb shell 'cd /data/local/tmp/<dir> && LD_LIBRARY_PATH=. ./llm-profiler \
  -m model.gguf -c 1024 -ngl 0 -t 4 -fa 0 -p 256 -n 64 -r 3 --thermal-gate=required -o out.json'
```

Exit code 4 means the thermal gate refused the run (status above 1, or battery above 32.5 C, or unreadable).
The gate is checked before the model is loaded and again before the measured shape. Always pass `-c`:
llama tools default to the model's maximum context, which exhausted RAM on this phone.

## Storage and prefill benches

`storage-bench <file> [block] [total] [runs] [start] [--qd 1,2,4] [--io buffered|direct|auto]` drops the file's
page cache before each pass (return value of `posix_fadvise` is reported), proves it is empty with `mincore`, and
counts bytes fetched from storage through `/proc/self/io`. `cold=yes` requires that count to cover the pass.
`streaming-prefill-bench` takes the same `--qd` and `--io` flags and a `--cold` option.

## Serve-path benches

`tools/eval/perf-bench.py` (app master channel, real presets) and `tools/parallel-bench.py` (concurrent client
requests) write their reports atomically. Both change the phone state, so run them only after
`bash tools/phone-guard.sh`, and serialise the whole run:

```
flock build/gpu-bench/phone.lock python3 -I tools/eval/perf-bench.py <label>
```

`perf-bench.py` takes rates from the runtime's own `timings.prefillMs` and `timings.decodeMs` when present and
labels any browser-timed fallback in its `sources` field. A block whose thermal gate does not pass is recorded
as `skipped`, not measured.

## Rules that apply to every run

- One bench at a time on the phone (`build/gpu-bench/phone.lock`); benches only under `/data/local/tmp`.
- Compare before/after in interleaved order at the same thermal state; report medians and the spread.
- Never load a model above about 60% of `MemAvailable`, counting weights and KV cache.
- Remove the binaries and scratch files from `/data/local/tmp` when the series ends; do not touch the app's data.

## Panic attribution: who takes the memory

Use this when the phone reboots or panics after memory climbs. Status: host-checked only (fake adb and fake `/proc`,
`python3 -I tools/phone-mem-sampler-checks.py`); no on-device run has been performed with this watcher yet.

```sh
ADB=<adb path> SAMPLE_INTERVAL=1 tools/phone-mem-sampler.sh watch build/mem-runs/<run>   # Ctrl-C stops; creates the dir
```

Requires exactly one phone in the `device` state (the script fails with any other count and never stores a serial).
It runs one `adb shell` for the whole loop, so the phone only ever runs read-only commands: no root, no `dumpsys`
in the fast loop, no `logcat -c`. Each sample is written to the host as it arrives, so the rows survive a panic.

Files in `build/mem-runs/<run>/`:

| File | Content |
| --- | --- |
| `samples.tsv` | one row per second: `device_epoch_s`, MemFree, MemAvailable, Cached, Shmem, AnonPages, Mapped, SReclaimable, SUnreclaim, KernelStack, PageTables, SwapFree, Unevictable, Dirty, Writeback (`_kB`), then the vmstat counters pswpout, pgscan_direct, pgsteal_direct, allocstall_* , pgmajfault, workingset_refault_* (cumulative; read deltas) |
| `procs.tsv` | the 12 largest processes by VmRSS per sample: `device_epoch_s`, rank, pid, name, VmRSS, RssAnon, RssFile, RssShmem (kB) |
| `device-stream.txt` | the raw phone output as received, including any opt-in `dumpsys` block |
| `logcat.log` | `logcat -b all -v epoch`; the epoch matches `device_epoch_s` |
| `kernel.log` | `dmesg -w`, only when the phone let the shell read dmesg without root; absent otherwise |

`-` marks a field the kernel does not expose. Processes without VmRSS (kernel threads) and unreadable pids are skipped.
The sampling period is about 1 s plus the scan time; `device_epoch_s` has 1 s resolution.
`DUMPSYS_EVERY=N` adds an opt-in `dumpsys meminfo` every N samples (slow, may perturb the app); it is off by default.

Decision table, read from the last ~6 s before the panic (check processes first, because AnonPages also counts them):

| Observation in `samples.tsv` / `procs.tsv` | Attribution |
| --- | --- |
| One process's VmRSS (or RssAnon) jumps by hundreds of MB | that process (pid and name in `procs.tsv`) |
| AnonPages, Slab (SReclaimable + SUnreclaim) and/or PageTables rise while no process in `procs.tsv` grows | kernel memory |
| pswpout delta spikes and SwapFree falls | zram (compressed swap) |
| Shmem rises | shared memory; the processes with a large RssShmem in `procs.tsv` map it |
| MemFree falls to 0 and nothing above is attributable | driver memory, allocated outside Slab and process RSS |

Caveats: a 1 Hz watcher cannot see a jump that completes between two samples; a process that exits is not in later rows;
a panic that stops the phone mid-row leaves a partial last row. Verify on the device before trusting any row.
Unverified until the first run: `dmesg -w` readability on the target phone, the availability of `sort`, `head`, `date`
and `read` in the phone shell, the period actually reached, and whether `RssShmem` is present on the target kernel.

## Memory attribution: thread tuner on and off (A/B)

Use this when the phone shows memory loss after a generation. Status: host-checked; a partial on-device run exists
(A1 and B1 only, different prompts, not a clean A/B; A2, B2, A3, B3 not run). In that run the tuner stopped with
`memory-pressure` 5 s after load, before benchmarking: a bug, fix in progress. Evidence: `build/screens-20261214T171752Z-ab/`
(see the 14/12/2026 entry of the status log). The watcher only reads the phone (`/proc`, read-only dmesg) and streams logcat; it never clears the
log buffer. Start it with `tools/phone-mem-sampler.sh watch build/mem-runs/<run>` (section above). Its `logcat.log`
is unfiltered (`-b all -v epoch`): select the NodeLLM tags from it when reading the app lines below.

App log lines (INFO, no user content): `Thread sweep started`, `Thread sweep waiting: <reason>`, `Thread sweep running`,
`Thread sweep ended: state=... stopReason=...`, `Thread bench start|end: contextAllocated=... availMem=... MemAvailable=...`,
`Engine load|release: ...`, `Memory trim ...` and `Memory trim skipped ...`. Waiting reasons: `startup`, `warm-up`,
`queued-requests`, `master-active`, `no-context`, `after-generation` (60 s after the last generation), `memory-wait`
(MemAvailable not yet steady above 1.5 GiB + 512 MiB: at least 4 polls over 10 s, none below the requirement, a fall of at most 64 MiB per 10 s; see `SweepMemoryReadiness`). Stop reasons: `memory-pressure` (MemAvailable fell more than 300 MiB between polls 2 s apart).

On-device procedure (A = automatic threads, B = manual threads, three repeats each, run in the order A B A B A B):

1. Take a fresh, verified app-data backup before changing any setting (`python3 -I tools/app-backup.py`). Start the phone
   charged, screen on, with no other heavy app in use.
2. Set the model preset's automatic-threads switch: on for A, off with a fixed thread count for B.
3. Start the watcher in one terminal before the run.
4. Load the model. Wait for `Thread sweep ended` (or the B arm: none). Send one fixed prompt and let it finish.
5. Leave the phone idle for 5 minutes, then stop the watcher and keep the files.
6. Compare MemAvailable at the generation end against 10 s and 20 s later, the pgscan/allocstall deltas in the same
   window, and whether the sweep stopped with `memory-pressure`. A reboot ends the run: keep the files as they are.
