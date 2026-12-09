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
