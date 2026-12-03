# Single-chat decode speed: limits, levers and results (December 2026)

Target device: Samsung SM-A528B (Snapdragon 778G: 1x A78 2.4 GHz + 3x A78 + 4x A55, ARMv8.2 dotprod, no i8mm/SVE,
Adreno 642L, Hexagon V68, ~15.6-17 GB/s DRAM shared by every unit). Reference model: Qwen3.5-2B Q4_K_M (hybrid
Gated DeltaNet + attention, ~1.27 GB of weights read per forward pass). Stand-in when RAM is short: limite-1b Q4_K_M.
Research survey: [speculative-decoding.md](speculative-decoding.md).

## 1. The physical bound

One forward pass streams every weight once. At ~16-17 GB/s that is ~75-80 ms for Qwen3.5-2B, i.e. at most
~12-13 passes per second. CPU, GPU and DSP share the same DRAM, so moving work to an accelerator does not raise
this bound. The only lossless way to emit more than ~12 tokens/s for one chat is to emit several verified tokens per
pass (speculative decoding). The speed-up is then (accepted tokens per pass) / (cost of a k-token verify pass).

## 2. Verify cost on this CPU (phone, measured)

A k-token verify batch hides under the weight read only while compute stays below it. 4x A78 reach ~150 GMAC/s on
the K-quant kernels (SDOT peak ~412 GMAC/s); A55 cores run them ~5x slower and make every batch slower when used.
limite-1b, all patches, ms: N=1 52, N=2 69, N=3 74, N=4 77, N=5 ~111, N=6 121, N=7 126, N=8 ~125.
Consequence: drafts longer than 3 (batches > 4 rows) rarely pay. x10 would need ~10 accepted tokens per pass at
~1-pass cost; neither the CPU (compute) nor the drafters (acceptance) come close on general text.

## 3. Losslessness requires batch invariance

Speculative output equals plain greedy only if each token's logits are bit-identical whether it is decoded alone or
inside a verify batch. On ARM they were not (fused vs separate multiply-add in the Q6_K gemm, tinyBLAS above a row
count, flash-attention split-KV, the two-pass head used only for <= 2 rows). `native/patches/batch-invariant-8bb3cf0.patch`
makes every batch of <= 64 rows use the single-row arithmetic; `output-head-policy.hpp` sets
`LLAMA_TWO_PASS_MAX_ROWS=64`. Phone: speculative = greedy for 512/512 tokens on code, doc and chat prompts; logits
of widths 1..40 identical. Any new kernel must keep the same float operations per output element for N=1 and N<=64
(checked with a per-op bitwise harness for widths 1..32 and a logits comparison of W-token batches against
single-token decode).

## 4. Drafters (acceptance)

| Source | Result (phone unless noted) |
| --- | --- |
| N-gram prompt lookup | code x1.36, doc x1.22, chat x1.04 |
| Suffix index + per-user history | JSON x1.66, code rewrite x1.29, chat x1.10 (history = one similar earlier chat) |
| Replay of 26 real chats (host model) | 1.20 accepted tokens per pass, ~x1.06 |
| MTP head (Qwen3.5 NextN) | one step costs 0.25-0.3 of a pass; loses on free text; off by default |
| Tree drafts (top-2 branches) | +1-2 % acceptance, minus a 19 MiB recurrent-state copy: net loss |

The history index is per user (`native/user-history.hpp`, keyed by the cache owner hash): draft hits are a timing
side channel, so it is never shared across users.

## 5. Accelerators (phone, measured)

- GPU (OpenCL, Adreno 642L): a bit-exact Q4_K kernel is 3-4x slower than 4 A78 cores; CPU+GPU row splits are equal
  or slower (DRAM contention, ~0.1 ms launch). Not used for decode.
- Hexagon V68 DSP: correct but slower than the CPU (prompt 26 vs 95 t/s, decode 8.9 vs 11.9). Not integrated.
- NNAPI NPU: no driver on this phone.

## 6. CPU engine work that ships (bit-exact)

| Patch | Effect (limite-1b, phone) |
| --- | --- |
| neon-wide | wide K-quant gemm for >= 8 rows; multi-column Q2_K/Q6_K head kernels (~2x on the head at N>=2) |
| overhead | pin threads to the fastest cores (scheduler was using A55), weight prefetch by idle threads: N=1 -8..9.5 % |
| repack-short-batches (regenerated) | 6-7 row batches in one 8-row gemm: -16..20 ms |
| overhead2 | scalar-broadcast binary ops, multi-thread logits tanh/scale and softmax: N=1 -3..3.6 % |
| attention | one f16 K/V row load for all GQA heads (same per-head float order): N=1 -1 % at 515 tokens, -10 % at 8120 |

N=1 decode on limite-1b went from ~62 to ~54 ms (p_code). Threads: 4 on the big cores is best; adding A55 hurts.

## 7. Where the remaining time is (limite-1b, N=1)

Matmuls ~45 ms of ~51 ms at ~16.2 GB/s (floor ~43 ms); small ops ~5.7 ms; attention kq/kqv at long context ~6 ms
against a ~2.4 ms floor (attention patch: 71.6 -> 64.5 ms/token at 8120 tokens). Flash attention is slower
from ~1K tokens on this phone and changes greedy output at long context, so it stays off. Expected single-chat outcome: roughly x1.2 from the engine and x1.05-1.7
from speculation depending on the text, i.e. far from x10 for general chat on this device. Qwen3.5-2B in-app numbers
are pending a phone UI session (the phone locks itself; the lock screen is never touched).
