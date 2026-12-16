# Prefill investigation: Ternary-Bonsai-2-4B-Q2_0 on SM-A528B

Status: code study; device measurements of 14/12 are in section 8. No phone, no ADB, no repository source edited in the original study. Timings are either the
user's on-device observation (MEASURED) or arithmetic (ESTIMATE / HYPOTHESIS). Nothing here is a
verified speedup.

## 1. Recommendation

1. The 8.9 tok/s prefill is most likely the CPU kernel path for `GGML_TYPE_Q2_0`. In the pinned
   llama.cpp tree (8bb3cf0), Q2_0 has a NEON dot product but no weight repack and no GEMM path.
   Prefill therefore runs one dot product per (weight row, prompt column), with no weight reuse
   across tokens. The measured prefill/decode ratio (8.9 / 5.6 = 1.6x) fits that: batched GEMM
   prefill should be several times faster than single-token decode.
2. Measure first (section 6): confirm the loaded CPU variant from logcat, then run the Q2_0
   shape microbenchmark (N = 1 vs N = 256 columns).
3. Largest expected effect: a Q2_0 repack plus GEMM/GEMV kernel, modelled on the existing Q1_0
   repack and the K-quant wide kernels. Expected effect UNMEASURED. The P3 variant change gave
   about 3.2x prefill on Q4_K models (`docs/p3-cpu-variants.md`), a different format; it is only
   an analogy.
4. Independent of the kernel: the 180 s warm-up limit is shorter than the time the prefix needs
   at 8.9 tok/s (about 322 s for 2,869 tokens). The background warm-up cannot finish on this phone
   and model, so its work is discarded and it holds the inference lock for 180 s on every load.

## 2. Evidence (code)

Pin: `.tools/manifest.json` gives llama.cpp `8bb3cf0d216a5ae48360179f2931daf284be4d01`. The
Android build compiles the patched copy `build/llama-patched/` (from `tools/llama-source.sh` and
`native/patches/*.patch`). The patches do not touch Q2_0 (`grep -n Q2_0 native/patches/*.patch`
is empty). Paths below are under `.tools/llama.cpp` unless stated.

### 2.1 Q2_0 kernels (question 1)

| Item | Location | Finding |
| --- | --- | --- |
| Type traits: `from_float=quantize_row_q2_0`, `vec_dot=ggml_vec_dot_q2_0_q8_0`, `vec_dot_type=Q8_0`, `nrows=1` | `ggml/src/ggml-cpu/ggml-cpu.c:234-239` | Dot against Q8_0 activations, one row per call. |
| Generic reference dot | `ggml/src/ggml-cpu/quants.c:177-222` | Scalar 2-bit unpack. Fallback. |
| NEON dot | `ggml/src/ggml-cpu/arch/arm/quants.c:222-294` | `vqtbl1q_u8`, shifts, mask, `ggml_vdotq_s32`; generic fallback at line 290 without NEON. |
| `ggml_vdotq_s32` | `ggml/src/ggml-cpu/ggml-cpu-impl.h:310-319` | Native `vdotq_s32` only with `__ARM_FEATURE_DOTPROD`; otherwise a `vmull_s8` emulation. |
| Repack type selection | `ggml/src/ggml-cpu/repack.cpp:4925-4975` | Instances for Q1_0, Q4_0, Q4_K, Q5_K, Q6_K, Q2_K, IQ4_NL, MXFP4, Q8_0. **No Q2_0.** Q1_0 (sibling 1-bit format) has `q1_0_4x4_q8_0` / `q1_0_4x8_q8_0`. |
| Repack eligibility | `repack.cpp:5130-5150`, `5196` | Null for Q2_0, so its tensors stay in the plain CPU buffer. |
| llamafile sgemm type switch | `ggml/src/ggml-cpu/llamafile/sgemm.cpp:3920-4222` | F32, BF16, F16, Q8_0, Q4_0, Q5_0, IQ4_NL. **No Q2_0.** |
| Mul_mat dispatch | `ggml/src/ggml-cpu/ggml-cpu.c:1244` (per-row `vec_dot`), `1311`, `1393` (llamafile calls) | Q2_0 falls to per-(row, column) `vec_dot`. Tiles are 16 x 16 (`blck_0`, `blck_1`): reuse is L1/L2 only. |
| K-quant wide GEMM | `native/patches/neon-wide-8bb3cf0.patch` header | Covers Q4_K/Q5_K/Q6_K and "2..16 column Q2_K"; not Q2_0. |

Answer to question 1: the ARM NEON/dotprod code for Q2_0 is the dot product only. There is no
ARM repacked or GEMM path for Q2_0. Q4_0/Q8_0 and the K-quants have both.

### 2.2 Build flags and variant (question 1, continued)

- `native/CMakeLists.txt:8-9`: `GGML_BACKEND_DL ON`, `GGML_CPU_ALL_VARIANTS ON`.
- `native/CMakeLists.txt:13`: `GGML_CPU_KLEIDIAI OFF`. `:33`: `GGML_NATIVE OFF`.
- `tools/build-native.sh:34-46`: arm64-v8a, android-28, Release. No `GGML_CPU_ARM_ARCH`.
- `ggml/src/ggml-cpu/CMakeLists.txt:193-202` (feature probes) and `:212-247` (per-variant
  `-march=armv8.2-a+dotprod` for 8.2_1, `+fp16` for 8.2_2, `+i8mm` for 8.6, SVE/SME for 9.x).
- Device: `docs/decode-speed.md:3`: 4x Cortex-A78 + 4x Cortex-A55, ARMv8.2 dotprod, no i8mm/SVE.
  `docs/p3-cpu-variants.md:83-84`: the phone loads `android_armv8.2_2` (DOTPROD, FP16); no i8mm.
- Variant selection: P3 scoring (`native/cpu-variant-pick.hpp`). Confirm the loaded library in
  logcat (`loaded CPU backend from libggml-cpu-...`, cf. `native/log-tests.cpp:15`). If an
  `armv8.0` variant loaded, `ggml_vdotq_s32` becomes the emulation (`ggml-cpu-impl.h:313-318`).

Conclusion: dotprod is enabled for the expected variant, so Q2_0 uses native SDOT. The missing
piece is weight layout and GEMM blocking, not the ISA.

### 2.3 Prefill graph ops (question 2)

- Linear attention (`GGML_OP_GATED_DELTA_NET`), CPU: `ggml/src/ggml-cpu/ops.cpp:11123` (per
  chunk), `:11277` (f32 entry), `:11318` (dispatch). The loop over tokens `t` inside each head is
  near `ops.cpp:11219`. Parallelism is across heads; each head state is S_v x S_v f32 (about 64 KiB
  at S_v = 128, which fits A78 L2). So the recurrence is sequential over tokens.
- Prefill uses the fused op: `src/models/delta-net-base.cpp:439-446` and `fused_gdn_ch = true` at
  `src/llama-context.cpp:320`. `build_delta_net_fused` was not read line by line (HYPOTHESIS that it
  emits the CPU op).
- Share of prefill: ESTIMATE only. Delta-net work per token is tens of MFLOP against about 7 GFLOP
  for the weight matmuls, so it is probably a few percent. To be measured (step C).
- Flash attention: `native/flash-attention-policy.hpp:26-35` turns it off for F16 V. Its header
  records a 12% prompt cost when on (Qwen3.5-2B Q4_K, 4 threads). Not a candidate here.

Upstream fixes after 8bb3cf0 were not checked (no upstream access in this study). Nothing is
claimed about them.

### 2.4 Threads, affinity, batches (question 3)

- Batch sizes: `core/src/main/kotlin/nodellm/core/BatchPlanning.kt:10-18` (n_batch 256 resident,
  512 streaming, n_ubatch = n_batch); applied in `native/engine-memory.cpp:35`. Prompt chunk =
  n_batch (`native/generation.cpp:83`).
- Prefill threads: `native/compute-pool.cpp:44-51` creates a separate batch threadpool with
  `threads_batch` workers (4 on this phone, same as decode).
- Affinity: `ggml_cpu_pin_mask` (patch `native/patches/overhead-8bb3cf0.patch`, source
  `build/llama-patched/ggml/src/ggml-cpu/cpu-pin.c:35-80`). Unless `NODELLM_CPU_PIN` says
  otherwise, it selects the `n_threads` highest-`cpuinfo_max_freq` CPUs and returns false when all
  cores are needed or the CPU is homogeneous. With 4 threads this selects the four 2.4 GHz cores.
  `compute-pool.cpp:41` calls it inside `make_pool`, so both pools are pinned. Prefill is therefore
  on the big cores, like decode. Unverified on the phone: no log line records the chosen mask.
- Thermal: `native/request-runtime.cpp:35-44` (`after_token`) runs only between generated tokens
  (`native/answer-loop.cpp:30`). The prefill stop lambda (`native/generation.cpp:68`) checks only
  cancellation and warm-up policy. So the thermal policy cannot lower prefill threads.
- Storage: `native/placement.hpp:53-66` (MAP_POPULATE for a dense model that fits the page cache);
  `native/bridge.cpp:56-71`. 92 faults in the first answer means the weights were resident.
  `unload-copied-pages` applies only to repacked tensors, not Q2_0.
- `n_rs_seq` is set on CPU (`native/engine-memory.cpp:41`), adding small per-token snapshot work
  in the delta-net op. Minor, HYPOTHESIS.

### 2.5 Warm-up, the 180 s limit and the abort (question 3, continued)

- `core/src/main/kotlin/nodellm/core/PrefixWarmupPolicy.kt`: `RUN_LIMIT_MILLIS = 180_000`. Its
  comment: a snapshot exists only after the whole prefix is decoded, so a shorter limit discards
  work. Stop reasons: `model-changed`, `model-switch`, `request-queued` (checked per chunk),
  `time-limit`.
- Flow: `android/app/src/main/java/nodellm/android/PrefixWarmup.kt:31-45` (`afterLoad`, `warm`) and
  `:55-61` (`warmOne`). Chunks of 64 tokens (`native/generation.cpp:14`).
- Abort: llama.cpp returns `2` for `GGML_STATUS_ABORTED` (`src/llama-context.cpp:1651`) after
  removing the failed ubatch's positions (`:2000-2015`). `native/decode-meter.cpp:11` raises
  `DecodeAborted`. The exact text "llama_decode failed ret=2" was **not found** in `native/` or the
  patched source; the expected pair is the ggml line "failed to compute graph, compute status: 1"
  plus `ret=2`. This is a cancellation, not a crash; confirm the wording in logcat.
- Context after cancel: upstream partial `seq_rm` on recurrent state can refuse
  (`src/llama-memory-recurrent.cpp:201-215`). The repository clears the whole sequence on any
  non-kept exit (`native/request-memory.hpp:17-22`), and prefix keeping is off for hybrid models
  (`native/generation.cpp:44-57`). So a cancelled warm-up leaves a clean context but loses its work.
  Verify with a logits/greedy check (step E).
- Why 180 s fails here: 180 s at 8.9 tok/s is about 1,600 tokens, while the prefix boundary is
  about 2,869 tokens (about 322 s). No warm-up can save a snapshot on this phone at this speed.

## 3. Prompt size (question 4)

- Measured: 2,949 tokens. Repository estimate: 2,821 (config A) to 3,040 (config B) with a proxy
  tokenizer (`docs/system-prompt-plan.md:102-111`). Tier targets: compact 900-1,200, standard
  1,600-2,000, rich about 2,400 plus tools (`docs/system-prompt-plan-proposal.md:20-24`, not measured).

Arithmetic (HYPOTHESIS: rate stays 8.9 tok/s, linear in tokens):

| Prefix tokens | Cold prefill |
| ---: | ---: |
| 1,000 | about 112 s |
| 1,500 | about 169 s |
| 2,000 | about 225 s |
| 2,869 (boundary) | about 322 s |
| 2,949 (measured) | about 331 s (333 s measured) |

The 180 s limit corresponds to about 1,600 tokens. A standard-tier prefix under 2,000 tokens still
misses the limit at this rate, so the limit must change or the rate must improve.

Precomputing the prefix at install or first load:
- Benefit: removes the first-turn wait for each (model, settings, tools) signature. Later turns
  already reuse the disk prefix (about 13 s).
- Cost: the same 322 s of lock and thermal load, now in the background. It must stay preemptible at
  chunk boundaries (already true) and needs a limit above 322 s, with progressive saves (for example
  at 1,024 and 2,048 tokens; `save_prefix` currently saves one boundary).
- UI: "preparing the model's prefix (about N min)" using the measured rate, instead of a blocking
  first turn. Invalidation follows the existing `PrefixSignature` key.

## 4. Ranked hypotheses

Effect directions are stated; magnitudes are UNMEASURED unless marked ESTIMATE.

| Rank | Hypothesis | Evidence | Expected effect if true | Confirm |
| ---: | --- | --- | --- | --- |
| H1 | Q2_0 has no repack/GEMM path: per-column `vec_dot`, no weight reuse. Prefill/decode ratio 1.6x. | `ggml-cpu.c:234-239`, `repack.cpp:4925-4975`, `sgemm.cpp:3920-4222`, `ggml-cpu.c:1244`; 8.9 vs 5.6 tok/s | Repacked Q2_0 GEMM should raise prefill (UNMEASURED). Time per column should fall with N. | Step B: time(N=256)/256 vs time(N=1). |
| H2 | Loaded variant is below `android_armv8.2_2`, so the dot is emulated. | `ggml-cpu-impl.h:310-319`, `ggml-cpu/CMakeLists.txt:212-247`, `docs/p3-cpu-variants.md:83-84` | Large slowdown of the whole Q2_0 path (UNMEASURED). | Step A logcat variant line. |
| H3 | Sequential delta-net prefill adds a non-trivial share. | `ops.cpp:11123-11320`, `delta-net-base.cpp:439-446`, `llama-context.cpp:320` | ESTIMATE: a few percent. Batching the recurrence would help. | Step C; GDN head count and S_v from GGUF. |
| H4 | The 180 s warm-up holds the lock and its work is discarded. | `PrefixWarmupPolicy.kt`, `generation.cpp:68`, `request-memory.hpp:21` | Certain by arithmetic: up to 180 s lost per cold load; first-turn time not reduced. | Step E log lines. |
| H5 | Prefill not pinned to the big cores (pin failed or A55 used). | `compute-pool.cpp:41-51`, `cpu-pin.c:35-80` | If pinning failed, ESTIMATE 20-40% loss. | Step D: `scaling_cur_freq` and `taskset` of the process during prefill; step C thread sweep. |
| H6 | Storage faults during prefill. | `placement.hpp:53-66`, user log (92 faults) | Ruled out for this run (92 faults). | Step F. |
| H7 | Thermal throttling during prefill. | `request-runtime.cpp:35-44`, `answer-loop.cpp:30`, `generation.cpp:68` | Ruled out for in-prefill thread changes; device may still be cool-clocked. | Step D. |
| H8 | Flash attention. | `flash-attention-policy.hpp:26-35` | Already off. Not a candidate. | Log line `flash=off`. |
| H9 | Synchronous prefix disk write inside the timed prefill. | `prefix-snapshot-engine.cpp:105-120`, `generation.cpp:86` | ESTIMATE: seconds, not minutes. Inflates logged `prefill_ms`. | Step E log `Prefix snapshot`. |

## 5. Fix options (ranked by effort)

1. Verify H2 and H5 from logs (minutes, no code).
2. Warm-up policy: estimate the warm-up time from the measured rate and skip if it exceeds the
   limit, or raise the warm-up limit with progressive saves at 1,024 and 2,048 tokens. Removes
   wasted lock time; first-turn time unchanged. Must remain preemptible.
3. Upgrade the llama.cpp pin only if an upstream commit adds Q2_0 repack/GEMM. None verified here.
   High effort (rebase all patches). Risk: numeric changes.
4. Backport a Q2_0 repack and GEMM kernel into `native/patches/`, modelled on the Q1_0 repack
   (`repack.cpp:3857`) and `neon-wide-8bb3cf0.patch`. Medium-high effort. Risks: must match
   `ggml_vec_dot_q2_0_q8_0` (check logits and greedy output); repacking copies weights into
   anonymous RAM (about 1.2 GB extra unless the mapping is released; `bridge.cpp:56` already avoids
   this for streaming). Unmeasured.
5. Product change: persist or precompute the prefix (section 3). Removes the first-turn wait, not
   the per-token cost.

## 6. On-device measurement protocol (master runs; not run in this study)

Rules: the master runs it on the own phone, under the phone lock (see `tools/eval/perf-bench.py`
header). Use `ANDROID_SERIAL` from `adb devices`; do not hard-code a serial. Record APK and model
SHA-256 and the patch set. Warm-up 2 runs, n >= 5, median and P90. Skip blocks whose thermal gate
fails (status > 1 or battery > 32.5 C).

Existing tools: `tools/eval/perf-bench.py` (production path, about 600-token prompt, per thread
count; run as `flock build/gpu-bench/phone.lock python3 -I tools/eval/perf-bench.py LABEL`),
`tools/build-batch-phone-bench.sh` with `native/batch-phone-bench.cpp` (`[threads] [master_ctx]
[slot_ctx]`, pushed to `/data/local/tmp`), `native/streaming-prefill-bench.cpp` (host only),
`BackendBenchmark.kt` (short prompt, too short for prefill).

Steps (`export ANDROID_SERIAL=<SERIAL>` first):

A. Variant, frequency, log lines:
```
adb logcat -c
# start one request in the app, then:
adb logcat -d -s NodeLLM:I | grep -E "loaded CPU backend|Prefix warm-up|prefill|flash=|KV cache|load request" > build/prefill/variant.log
adb shell grep -E "Features|CPU part" /proc/cpuinfo | sort -u
adb shell 'for c in 0 1 2 3 4 5 6 7; do echo "cpu$c $(cat /sys/devices/system/cpu/cpu$c/cpufreq/cpuinfo_max_freq) $(cat /sys/devices/system/cpu/cpu$c/cpufreq/scaling_cur_freq)"; done'
```
An `armv8.0` variant line means fix H2 before anything else.

B. Q2_0 shape microbenchmark (H1): a native bench built like `tools/build-batch-phone-bench.sh`
(`-march=armv8.2-a+dotprod+fp16`), one `ggml_mul_mat` of a Q2_0 weight (shape from the GGUF,
for example an MLP projection) at N = 1, 16, 64, 256 columns, 4 threads, warm-up 2, n = 5.
Report shape, dtype, median and P90. If time per column at N = 256 is near the N = 1 time, weights
are not reused (H1 holds).

C. Thread and ubatch matrix (H3, H5): `perf-bench.py` for threads 4, 6, 8 (prior A-series data:
4 best, `docs/decode-speed.md:103-108`, unmeasured for Q2_0). For ubatch 128/256/512 change the
preset (BatchPlanning), one value per block, cool phone.

D. Thermal and clock (H5, H7), in a second terminal during C:
```
while true; do date +%T; adb shell dumpsys thermalservice | grep -E "Thermal Status|Headroom" | head -3; adb shell dumpsys battery | grep temperature; sleep 5; done > build/prefill/thermal.log
```
For affinity, `adb shell taskset -p <pid>` and `/proc/<pid>/task/*/stat` during prefill.

E. Warm-up and cancellation (H4, H9): cold load, one long turn; grep `Prefix warm-up|Prefix
snapshot|stopped|ms=`. Expect `stopped (time-limit)` near 180 s. Then a second turn with the same
prefix: check `reused=` and that the greedy output (temperature 0) equals a reference run.

F. Faults and residency (H6): grep `fault_phase_line` and `read_resident_memory`; also
`adb shell grep -E "Cached|MemAvailable" /proc/meminfo` before and after a long turn.

G. Prefix-size sweep (section 3): fixed prompts of 1,000, 1,500, 2,000 and 2,949 tokens through
`/api/jobs` (as in `perf-bench.py`), temperature 0, n >= 5, reload before each size. Fit time
against tokens to test linearity.

Per block record: model SHA-256, APK SHA-256, variant, threads, n_batch, n_ubatch, flash, KV type,
prompt tokens, prefill ms (median, P90), decode tok/s, thermal status, battery temperature, big-core
frequencies, major faults, and errors.

## 7. Caveats

- Speeds come from one cold run and one warm turn; no n >= 5 runs exist for this model. All ratios
  are hypotheses until steps B, C and G are done.
- Not read: `build_delta_net_fused` body; GDN head count and state size from the GGUF.
- "llama_decode failed ret=2" is not in the repository; confirm the logged text.
- No upstream llama.cpp history was checked.
- The chosen CPU pin mask is not logged; H5 stays open.
- No source was changed and nothing was committed.

## 8. Device evidence, 14/12/2026 (SM-A528B, Ternary-Bonsai-2-4B-Q2_0)

Evidence: `build/screens-20261214T073615Z/` (logcat-full-warmup.txt, logcat-final.txt, mem.tsv, notes-summary.txt),
`build/screens-20261214T070250Z-prefix-v4/`, and the earlier cold run in `build/screens-20261213T225510Z/logcat-warmup.txt`.
APK `cf44bf7b…`, 479,649,069 bytes. Levels: MEASURED on the phone unless marked.

Measured prefill (prompt 2946 tokens, chunked warm-up, cold cache):

| Chunk | Boundary | New tokens | Prefill (ms) | Rate (t/s) | Snapshot (bytes) |
| --- | ---: | ---: | ---: | ---: | ---: |
| 1 | 1024 | 1024 | 116,494 | 8.8 | 86,270,772 |
| 2 | 2048 | 1024 | 121,376 | 8.4 | 119,849,780 |
| 3 | 2869 | 821 | 101,295 | 8.1 | 146,772,012 |

- Warm-up total 339,803 ms. Each chunk ran under `limit=180000ms`, so the 180 s limit was not hit.
- First user turn: 118 new tokens, reused 2869, prefill 13,564 ms, rate 8.7 t/s (MEASURED).
- Reload from disk: `ms=228`, `reused=2869` (MEASURED).
- Earlier cold prefill of the same prefix (2948 tokens, reused 0): 332,654 ms at 8.9 t/s (run of 13/12).

Corrections to the sections above:
- Section 1, point 4 said the warm-up "cannot finish on this phone". Superseded: at about 8.1-8.8 t/s, the
  prefix finishes in three chunks of at most 180 s each (about 340 s in total). Each chunk still holds the
  inference lock for its whole duration. The 180 s limit is still fixed until a rate is recorded.
- Section 3 arithmetic (linear, 8.9 t/s) matches the measured chunk rates within about 10%.
- Model size wording (2B or 2-4B): NOT corrected. The GGUF is not on the host (search of `<home>`
  found no `Ternary-Bonsai*` file), so it cannot be read. The device log names the file `Ternary-Bonsai-2-4B-Q2_0.gguf`.

Q2_0 layout (read from the pinned tree, `.tools/llama.cpp/ggml/src/ggml-common.h:187-198`):
- `block_q2_0`: 64 weights, one 2-byte scale, 16 bytes of 2-bit values: 18 bytes per 64 weights, 2.25 bits per weight.
- `block_q4_0`: 32 weights, one 2-byte scale, 16 bytes of 4-bit values: 18 bytes per 32 weights, 4.5 bits per weight.
- ARITHMETIC: the same 64 weights take 36 bytes as Q4_0, twice the Q2_0 size. A Q2_0 to Q4_0 re-encode grows
  the weight bytes of the converted tensors by about 2x; the load plan and RAM estimate must account for it.

Option: exact Q2_0 to Q4_0 re-encode (HYPOTHESIS, not implemented):
- It is exact only if every dequantized Q2_0 value of a 32-weight group is representable by one Q4_0 block
  (its scale and offset). The check must be made per tensor, not assumed.
- Host bit-exactness gate, required before any device run: dequantize every converted tensor under both formats
  and require max absolute difference 0. Then require identical logits and identical greedy output on fixed
  prompts. The host has no Q2_0 GGUF, so this gate cannot run yet.
- Acceptance criteria, measured on the phone with the same prompt and settings:
  - prefill at least 2x the 8.1-8.8 t/s baseline above;
  - decode within -5% of the Q2_0 baseline;
  - identical greedy output on the fixed prompts;
  - the RAM increase for the converted weights reported, not estimated.
- Failure mode: if the per-group check fails, the option is rejected; a lossy re-encode is not a candidate.
