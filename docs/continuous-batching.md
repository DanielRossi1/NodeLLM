# Continuous batching (parallel requests)

Status (2 December 2026): implemented and verified on the host only. Not installed or measured on the phone.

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

Other context options in parallel mode: `n_outputs_max ≥ N + 1` (one logits row per lane per step) and `n_rs_seq = 0`.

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

A lane run alone in the parallel context reproduces the single-sequence greedy output exactly. Lanes decoded together
use batched matrix products whose rounding differs from one-token decodes: on the host, with llama.cpp alone, two
sequences decoded in lockstep differ from the same sequence decoded alone by up to 0.52 (Qwen3-0.6B Q8_0) and 0.97
(Qwen3.5-2B Q4_K_M) in a logit over 16 steps. The tests therefore accept a concurrent lane whose greedy text first
differs from the solo reference only where the reference's top-2 gap is below twice that measured difference;
observed divergence points had gaps of 0.0095–0.44.

## Tests

- `native/batch-step-tests.cpp`, `native/batch-group-tests.cpp` (fake runner, threads; also clean under
  ThreadSanitizer) in `tools/check-native.sh`.
- `tools/batch-host-tests.sh` → `native/batch-llama-tests.cpp` with Qwen3-0.6B-Q8_0 and the Qwen3.5-2B hybrid:
  lane alone equals reference; four concurrent lanes (master + 3 clients) with a step sampling all four; a cancelled
  lane (reason 2, sequence cleared) beside an unaffected one; a 400+ token prompt prefilled in chunks while two lanes
  decode; master-lane reuse and owner isolation; lane limits. Not in `check.sh` (needs the llama host build and GGUFs).
- Kotlin: `ParallelSlotChecks` (admission, priorities, master lane, cancel, exclusive drain, lane plan),
  `ParallelEngineChecks` (JobEngine with a lane backend), `AdminChecks` (route).

## Open

- Phone measurement: aggregate t/s with 2–4 clients, master latency while clients run, RAM of the lanes.
- Per-lane prompt cache for clients, speculative decoding with one active lane, and a phone-side end-to-end test
  (androidTest) of `nativeGenerateSlot`.
