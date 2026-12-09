# Continuous batching (parallel requests)

Status (7 December 2026): compiled into the APK (assembleDebug passed). Phone: one bench session on the SM-A528B,
not installed in the app; its numbers predate the fused-attention change. Host: `tools/batch-host-tests.sh` passes on
Qwen3-0.6B Q8_0 and a Qwen3.5 0.8B hybrid. The parallel context uses fused attention, so a lane decodes bit-identically
beside other lanes (drift test: logits and KL 0). Unfused attention summed over the unified cells and was not
row-invariant. Residual: a lane released mid-run leaves free cells below the others, the next token lands in a lower
cell and fused attention sums in cell order, so a near-tie can flip (tolerance 0.05 in batch-prefix). Prefill pieces
over 64 rows keep their own rounding. Fused attention costs decode speed on the phone (earlier notes quote about 9%;
not re-measured for the parallel context). The default (1 request) is unchanged and exact.

## Why

Decode on the phone is memory-bound: one llama_decode with several sequences reads the weights once for all of them.
`llama-batched-bench` on the SM-A528B (Qwen3.5-2B Q4_K_M, 4 threads) measured 11 t/s for one sequence and
25.9 / 28.2 / 30.4 t/s aggregate for 4 / 8 / 16. Before this change the node decoded one request at a time.

## Setting

- Administration → Priority → **Parallel requests**, 1 to 4, default 1. Stored in the app preferences
  (`parallel-requests`, `ParallelRequestsSetting`), route `PUT /api/admin/parallel` (native master channel only).
  Saving reloads a loaded model so the lanes and their KV change at once.
- **1 = the previous behaviour, unchanged**: one job at a time, single-sequence context, prompt cache, prefix
  snapshots, step checkpoints, speculative decoding, warm-ups.
- **N ≥ 2**: N client requests decode together, plus one lane reserved for the master (the phone). The master never
  waits for a client request to end: it joins the running lanes at the next decode step.

## Lanes and memory

One llama context with `n_seq_max = N + 1`, unified KV (`kv_unified = true`), `n_ctx = C + N × S`:

| Lane | Sequence | Holds | After the request |
| --- | --- | --- | --- |
| Master | 0 | up to the loaded context C | kept for the same owner after a normal finish (prefix reuse) |
| Client | 1..N | up to S tokens (prompt + output) | cleared |

Each request's prompt + maximum output is checked against its lane limit, so the lanes never overflow the shared
buffer. S comes from `ParallelSlots.plan` (core): at most 4096 tokens and at most the loaded context; the client KV
(N × KV(S)) must fit a quarter of the RAM left after the weights and the master lane, measured right after the load.
The plan halves S down to 2048, then reduces N; if nothing fits, or the model streams its weights from storage, or the
KV size is unknown, parallel requests stay off and the reason is shown in Administration and in Status → Engine memory.
The KV allocation is visible in the existing buffer breakdown (it is one context); Status also shows the lanes,
their size and the aggregate sampled tokens/s over the last 32 steps.

Other context options in parallel mode: `n_outputs_max ≥ N + 1` (one logits row per lane per step), `n_rs_seq = 0`,
and flash (fused) attention enabled (`apply_parallel_params`, see Numerics). The single-sequence path keeps its own choice.

## What parallel mode does not do

Single-sequence machinery is bound to sequence 0 of a single context and stays on the N = 1 path only:
speculative decoding (n-gram and MTP drafts), prefix snapshots and warm-ups (`generateWarmUp` returns at once),
step checkpoints, the logits probe. Client lanes have no prompt cache; the master lane reuses its own kept sequence
(transformers: common prefix with a cut; recurrent, hybrid and sliding-window models: only when the new prompt extends
the kept sequence as a whole). Exclusive work (thread sweeps, tokenizer endpoints) waits for the lanes to drain and
runs alone. Streamed weights keep N = 1.

## Native design (`native/`)

- `batch-step.hpp` (pure): `pack_step` (master submissions first, then submission order, within `n_batch`),
  `gather_complete` (step when every live slot waits, or after a 3 ms window), `prefill_chunk` (whole batch alone,
  a quarter, at least 32, when other slots are live), `lane_reuse`, `StepMeter` (aggregate t/s).
- `batch-group.{hpp,cpp}`: the step rendezvous. Each request runs on its own thread (the JobEngine lane thread) and
  calls `submit(seq, pos, tokens, sampler)`. One waiting thread becomes the leader, packs the pending submissions into
  one `llama_batch` with explicit positions and sequence ids, releases the lock for `llama_decode`, then hands every
  slot the row of its last token. Sampling reads the context's logits, so it runs under the group lock, and the next
  decode waits until every slot of the previous step has sampled. `exclusive()` runs memory operations (sequence
  clear, reuse cut) between steps. A failed decode fails every slot of that step.
- `batch-engine.{hpp,cpp}`: lanes (`acquire`/`release`, `LaneLease`), lane limits, master-lane reuse,
  `apply_parallel_params` (called from `context_params` when `engine.parallel > 1`), and the prompt mutex that
  serializes template rendering and tokenization (also taken by `nativePromptTokens`).
- `slot-run.{hpp,cpp}`: one request in a lane: chunked prefill, then token-by-token decode with the same stop rules
  as `generation.cpp` (end of generation, output limit, cancellation between steps, reasoning budget closing
  `<think>`, repetition guards). No JNI; `slot-jni.cpp` adapts the Kotlin `TokenSink` and exposes
  `nativeConfigureParallel`, `nativeGenerateSlot`, `nativeParallelStats` (`NativeBatchJni.kt`).
- `nativeGenerate` and the logits probe refuse to run on a parallel engine.

Prefill and decode are interleaved: a new request's prompt goes in chunks that share steps with the other lanes'
decode tokens, so running lanes keep producing tokens while it prefills (each such step is slower).

## Scheduling (`core/`, `gateway/`)

- `PriorityScheduler` keeps a set of running jobs; `SlotAdmission.pick` decides admissions. With one client slot
  nothing starts beside a running job (the old rule, master included). With N ≥ 2: the oldest master job starts as
  soon as no master job runs; clients start by priority score (endpoint + key levels, capped aging) while fewer than N
  clients run. Exclusive jobs start only when nothing runs; at the head of their lane they stop further admissions so
  they cannot starve. A cancelled job keeps its lane until its thread exits.
- `JobEngine` syncs `scheduler.clientSlots` from `InferenceBackend.parallelSlots` whenever nothing runs. With N ≥ 2
  every generation runs on its own `JobRunners` thread and calls `generateInLane(master, …)`; controls stay on the
  worker. With N = 1 everything runs inline on the worker, as before.
- `NativeBackend.generateInLane` runs `runGeneration` without the backend lock; the rolling window of a client is
  fitted to S.

## Numerics

A lane run alone in the parallel context reproduces the single-sequence greedy output exactly.

Before the fix, lanes decoded together were not exact. Unfused attention reduces over all unified-cell rows, so a
lane's sum depended on where its cells sat among the other lanes' cells. On the host, Qwen3-0.6B Q8_0 lanes in
lockstep differed from solo decoding by up to 0.56 in a logit over 16 steps, and a hybrid client lane flipped at
step 16 with a gap of 0.054.

The fix is fused attention in the parallel context. It visits only the lane's own cells, so a lane's arithmetic is
the same as alone. Host result (Qwen3-0.6B Q8_0 and the Qwen3.5-0.8B hybrid): lanes decoded together give logits
bit-identical to solo decoding (0 differing tensors, KL 0), and mixed decode and tail batches show 0 differing tensors.
The single-sequence default path does not change.

Residual: fused attention sums in cell order, not position order. When a lane is released, its cells become holes
at lower indices. The next token of a surviving lane can land in one of those holes, so its newest position is summed
first, and a near-tie can flip. One batch-prefix test shows this at step 15 with a gap of 0.016. The test tolerance is
0.05, documented in the test. Exact decoding under this residual needs position-ordered cells per lane or a
position-sorted kernel. Prefill pieces longer than 64 rows keep their own rounding (256 versus 64-row pieces differ by
0.3 in a logit, KL 2e-5).

## Tests

- `native/batch-step-tests.cpp`, `native/batch-group-tests.cpp` (fake runner, threads; also clean under
  ThreadSanitizer) in `tools/check-native.sh`.
- `tools/batch-host-tests.sh` → `native/batch-llama-tests.cpp` with Qwen3-0.6B-Q8_0 and the Qwen3.5-2B hybrid:
  lane alone equals reference; four concurrent lanes (master + 3 clients) with a step sampling all four; a cancelled
  lane (reason 2, sequence cleared) beside an unaffected one; a 400+ token prompt prefilled in chunks while two lanes
  decode; master-lane reuse and owner isolation; lane limits. Not in `check.sh` (needs the llama host build and GGUFs).
- Kotlin: `ParallelSlotChecks` (admission, priorities, master lane, cancel, exclusive drain, lane plan),
  `ParallelEngineChecks` (JobEngine with a lane backend), `AdminChecks` (route).

## Measured on 7 December 2026 (one run per number, not medians)

SM-A528B, Qwen3.5-2B hybrid (Q4_K_M by SHA-256), 4 threads, master context 2048, lane context 1024:
aggregate 10.0 / 14.2 / 20.6 t/s for 1 / 2 / 4 lanes; a shared 314-token prefix: first prefill 5.4 s, adopting 0.19 s.
These numbers were taken before the fused-attention change, so they describe unfused parallel attention. They must be
re-measured with the current build before any speed claim for parallel mode. Phone-side exactness has not been measured.
The latency budget did not lower the inter-token latency of a decoding lane during a long prefill (median 2.0 s on,
1.1 s off), so it is opt-in (`set_latency_budget(true)`), off by default.

## Open

- Bit-exact parallel decoding is host-verified with fused attention (see Numerics). Open: the residual cell-order
  near-tie after a lane finishes (position-ordered cells per lane or a position-sorted kernel), phone measurement with
  fused attention, and the tolerance in the batch-prefix test (0.05) for as long as the residual exists.
- Single-lane speculation: `DecodePort` / `LanePort` and `submit_rows` exist and are tested, but `slot-run` does not use them.
- Per-lane prompt cache for clients, speculative decoding with one active lane, and a phone-side end-to-end test
  (androidTest) of `nativeGenerateSlot`.
