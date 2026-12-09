# llm-profiler

Command-line profiler for one llama.cpp inference run on Android arm64. It reports, per phase,
wall time plus background-sampled memory, CPU, frequency, thermal and battery data, so you can
see where time, memory and energy go. Status: host selftest passes; on the SM-A528B the thermal-gate refusal
path and a functional run (gate off, device hot) were verified; no gated baseline yet. See docs/measurement-rig.md.

## Build

```
bash tools/llm-profiler/build.sh <llama-bin-dir> <out-dir>
# e.g.
bash tools/llm-profiler/build.sh build/gpu-bench/opencl-split/b/bin build/llm-profiler/opencl
```

Uses the repo NDK (`NDK=` / `CXX=` / `LLAMA_SRC=` override), the headers in `build/gpu-bench/src`
and links `libllama`, `libggml`, `libggml-base` dynamically (rpath `$ORIGIN`, `c++_shared`).
`src/llama-ext.h` is included for `llama_get_memory_breakdown`, an unstable staging API: rebuild
against the same llama.cpp revision as the libs. Host unit check of the JSON/percentile helpers:
`g++ -std=c++17 -Wall -Wextra -I tools/llm-profiler tools/llm-profiler/selftest.cpp tools/llm-profiler/thermal_gate.cpp tools/llm-profiler/sources_gpu.cpp tools/llm-profiler/sources.cpp tools/llm-profiler/sources_hw.cpp tools/llm-profiler/sysfs.cpp -o build/llm-profiler-selftest && build/llm-profiler-selftest`.

## Run on the phone

Push the binary next to the libs (including `libc++_shared.so` and the backend `.so` files) and run
with `LD_LIBRARY_PATH=.`, e.g. in `/data/local/tmp/nodellm-gpu/<variant>/`:

```
LD_LIBRARY_PATH=. ./llm-profiler -m model.gguf -ngl 99 -p 512 -n 128 -t 4 -fa 0 -r 3 -o out.json
```

Flags: `-m -ngl -c -p -n -t -fa 0|1 -ub -b -r --op-timing --sample-ms (50; 0 disables sampling) --verbose -o`.
Prefill is chunked by `-b` (one `llama_decode` per chunk); every rep starts from a cleared KV cache
and the last prefill stays in place so decode runs at depth `-p`. `-c 0` means `p + n + 32`.

## Output

Stdout summary plus full JSON (`-o`): args, devices, system info, model/context sizes, load
progress times, per-buffer memory breakdown, phase table with sampler aggregates
(mean/min/max/first/last/sum), prefill tok/s, decode latency percentiles, `llama_perf_context`
cross-check, op table (optional), captured llama/ggml log, and an `unavailable` list.

## Metrics and caveats

- Phases: backend_init, model_load, ctx_create, warmup, prefill, decode. Phases shorter than
  `--sample-ms` may have no samples (shown as n/a).
- RSS/HWM/Swap from `/proc/self/status`; PSS* from `smaps_rollup` (walks all mappings, adds a small
  sampling cost); `io_read_bytes` from `/proc/self/io`. Any of these may be unreadable.
- CPU% is percent of one core from utime+stime ticks (10 ms resolution); page faults are cumulative
  counters (use last-first per phase).
- cpufreq `scaling_cur_freq` and up to 12 thermal zones are sampled where readable.
- Battery: `current_now`/`voltage_now` assumed uA/uV. Power and energy use |I|*V because the sign
  convention is device specific and unverified; the raw signed current is also recorded. Battery
  power is whole-device and coarse, not per-process.
- Memory breakdown is read after warmup (compute buffers exist then); it is a llama.cpp
  allocation figure, not measured RSS.
- `llama_perf_context` is reset after warmup and covers all prefill reps plus decode.
- Decode uses a fixed token, no sampling; per-token times include `llama_synchronize`.
- `--op-timing` makes `cb_eval` return true on every ask, forcing per-node evaluation and sync:
  totals and latencies are inflated and backend overlap is lost; use for relative attribution only.
  Time between a node finishing and the next ask is reported as "(scheduler gap)". Rows are keyed
  by (ggml op, buffer name); a null buffer shows as "(no buffer)".
