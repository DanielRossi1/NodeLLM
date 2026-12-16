# Speculative decoding: research notes for a lossless phone decoder

Research date 2026-12-03; papers and repositories are named inline.
Scope: single-stream, greedy-lossless decode of Qwen3.5-2B Q4_K_M on a
Snapdragon 778G (about 15.6 GB/s). Numbers below are published or third-party
unless marked "ours". Nothing here was measured by this project.

## Bottom line

- No published result shows a lossless 10x single-stream speedup on a phone,
  and none shows 5x against an optimized plain-decode baseline on free chat.
- Every ">=5x" claim found is either against a weak baseline (WebLLM, mllm NPU),
  on repetitive agentic workloads with long history (SuffixDecoding), or both.
- Mean accepted tokens per pass (tau) for model-free drafters on mixed tasks is
  about 1.6-2.4. High tau (6-8) appears only when output copies history.
- Lossless needs two things beyond drafting: verify batch cost close to 1 token,
  and a decode path whose logits do not depend on batch width (see below).

## 1. Drafters without an external draft model

Measured by the authors, mean accepted tokens per step (tau) and speedup:

| Method | Task | tau | Speedup | Source note |
| --- | --- | --- | --- | --- |
| Prompt lookup (PLD) | SWE-Bench | 3.2 | 1.5x (SuffixDecoding paper, derived) | 8xH100, bs 1 |
| SuffixDecoding | SWE-Bench | 7.8 | 2.5x vs vanilla | same |
| SuffixDecoding | AgenticSQL | 6.3 (hybrid 7.5) | 5.3x vs vanilla | same |
| SuffixDecoding alone | Spec-Bench chat / code | 1.75 / 2.0 | about 1x | needs EAGLE-3 fallback to reach 2.5x |
| Suffix tree, 16 nodes | 11 mixed tasks | 1.73 | n/a (replay sim) | WebGPU paper |
| Prompt lookup, 8 nodes | same | 1.62 | n/a | same |
| Context mixing, 32 nodes | same | 1.83 | n/a | same |
| + session memory | same | 2.40 (JSON 3.23, code 3.32, GSM8K 2.69) | n/a | same |
| Lookahead / Jacobi + n-gram pool | MT-Bench / code | n/a | 1.8x / up to 4x (8 GPUs) | LMSYS; 1.5-2.3x on one GPU |

- Global history (previous requests) beats per-request history on 7 of 8
  AgenticSQL tasks. Cross-request memory is the largest drafter gain found
  (1.83 to 2.40 tau). Our app already keeps chat history: reuse it.
- Self-speculative layer skipping is weak at this scale: LayerSkip 1.34-2.16x
  (needs training), SWIFT 1.3-1.6x, Kangaroo 1.68x on MT-Bench. Draft cost is
  a fraction of a memory-bound pass, so it cannot pay on a 2B model.
- EAGLE-3 up to 6.5x is a peak GPU claim; independent reports 2.5-4.8x.
  Needs a trained head for our exact model: none exists for Qwen3.5-2B.
- MTP: a published large-model report gives 85-90% acceptance of the 2nd token (1.8x TPS).
  Qwen3.5-2B config declares `mtp_num_hidden_layers: 1`; a community extraction
  of the official head is 116 MiB BF16 (15 tensors). One head chains only 1
  draft well: reused recursively, acceptance falls (FastMTP paper). A
  community test with 2 draft tokens on an INT4 2B showed about 55% acceptance
  (no baseline given). Ours: MTP x1.26-1.35 repetitive, x0.79-0.89 free text.
- llama.cpp MTP (PR 22673, merged 2026-05-16): 0.72-0.83 acceptance and about
  1.7-2x on 27B/35B-A3B GPUs, n_draft 2-3. Issue 23302 reports divergence from
  the baseline at n_draft 3 but not 2 (cause unconfirmed).

## 2. Verification on hybrid recurrent models (Gated DeltaNet)

- Linear layers keep a fixed-size state, so rejecting a draft needs rollback.
- vLLM: snapshot after every draft token, pick the one matching the accepted
  prefix (1 read + T writes per step). Verify of T=8 costs almost 5 plain steps
  at batch 256 on 120B-class GPU models (NVIDIA ReplaySSM blog).
- ReplaySSM: log the draft inputs, commit by moving a pointer; verify of 8
  tokens about one plain step; 1.85-2.10x spec throughput vs vLLM. Reported
  integrated in TensorRT-LLM, vLLM, SGLang, FlashInfer (vendor claim).
- SGLang native tree verify saves per-node snapshots (12.3 GiB/round at 256
  nodes, DForkTree paper claim). TreeWY (Oct 2026, Qwen3.5 35B/397B): tree WY
  transform, one triangular solve, no per-node state; throughput gain only where
  memory binds, few percent cost otherwise. STree (2025): tree decoding for SSMs.
- llama.cpp: speculative checkpointing for recurrent modules (PR 19493, merged
  April 2026) is slower than seq_rm because a partial accept re-runs a shorter
  batch. Our pinned tree has `n_rs_seq` snapshot planes per sequence (header
  `llama-cparams.h`); MTP rollback fix is in a later upstream release (b10731).
- Implication: for a 2B phone model the state is likely small (size not measured here);
  a linear draft chain with per-position snapshots (or replay of the accepted
  prefix) is cheap. Tree branching needs per-branch state or TreeWY-style math;
  it is not needed until chain tau saturates.

## 3. Bit-exact verification (batch invariance)

- Thinking Machines (Sept 2025): invariance requires a fixed reduction order per
  output element. Break points: split-K matmul, different tile or instruction
  per batch size, split-reduction in RMSNorm, split-KV with fixed split count,
  reducing cached and new K/V separately. Cost: matmul about 20% slower on GPU,
  end-to-end 1.6x-2.1x slower on Qwen3-8B.
- Vega-Fafnir (Intel, Nov 2026, Qwen3-0.6B bf16, GPU): verifying 4 prompt-lookup
  tokens changed 60% of 150 outputs vs width-1 decode; every first divergence
  had top-1/top-2 logit gap <= 0.375. KV entries written by wide passes are as
  noisy as the wide pass, so a margin gate that falls back to width 1 over that
  cache still differs (58/100). Fixed-width decoding makes drafted and plain
  identical (0/100) at 0.75 passes/token, but differs from the width-1 reference.
- WebGPU runtime (Oct 2026): fixed reduction order in every matmul and attention
  bucket plus 4-bit x 8-bit integer dot kernels; verify of N is bit-identical to
  N single steps; 8-token verify costs +19-77% on discrete GPUs. Without fixed
  order only 69-99 of 220 outputs matched greedy.
- Recipe for us: the single-token decode path must use the SAME kernel and the
  SAME per-row accumulation order as the batch path (not the other way round),
  including KV-cache writes, attention, norms and the lm_head. Integer dot
  products (q8 activations x q4/q5 weights) are associative within a block, so
  exactness hinges on the float parts: per-block scale multiply order, row sums,
  attention softmax and the final logit reduction. Verify with a per-width test
  comparing logits bitwise for widths 1..32.

## 4. Small-N quantized GEMM on ARMv8.2 dotprod

- llama.cpp repack and KleidiAI pick SME2, then I8MM, then dotprod. The A78 has
  no I8MM; only dotprod applies. KleidiAI numbers found are for other cores
  (M4, RPi5: 1.5-1.9x Q4_K prefill from repack); no A78 figure was found.
- T-MAC (LUT, no dequant): up to 6.6x kernel speedup at 1-2 bit; at 4 bit
  GEMV only 3.1x single-thread and 1.3x end-to-end on M2 Ultra; OnePlus 12
  Llama-2-7B 4-bit 10.19 vs 8.24 tok/s (1.24x). Its LUT precompute grows with
  activation rows, so benefit at N=8-32 is unproven (our inference).
- No source gives a measured bandwidth fraction for the 778G. T-MAC says
  multi-thread GEMV is memory-bound. Ours: batch cost 95/99/102/101 ms for
  1/2/3/4 tokens, which implies N up to 4 is nearly free and the limit is
  bandwidth, as expected.
- A55 cores add bandwidth demand with low compute; thread count and pinning on
  big.LITTLE must be swept (mobile benchmark papers advise this).

## 5. Phone results at 5x or more

- sd.npu (arXiv 2510.15312): 3.81x vs mllm-NPU on Qwen2.5-1.5B (Redmi K60 Pro),
  5.25-8.15x on OnePlus 13 vs mllm-NPU; only 1.06-1.78x vs mllm-CPU. Lossless
  by strict verify. It relied on retrieval drafts of up to 32 tokens to fill NPU
  compute (>70% idle in verify) plus graph-switch hiding. Baseline was slow.
- WebGPU runtime: 3.5-8.6x vs WebLLM; speculation itself 1.8-3.2x over the
  optimized kernels on the workstation. Baseline weak; no phone.
- Lever (arXiv 2605.16786): 2.93x vs flash-offloaded autoregressive. Different
  regime (models larger than DRAM).
- Conclusion: the realistic published ceiling over a good plain decoder is
  about 2-3x on mixed tasks and 4-5x on highly repetitive tasks. 10x lossless
  single-chat has no precedent in the sources found.

## Ranked levers for Qwen3.5-2B, llama.cpp 8bb3cf0, SD778G

1. Exact invariance first: one kernel family for width 1..W so lossless holds
   (without it every other lever diverges after a prefix).
2. Cross-request and cross-chat history in the suffix drafter (tau 1.83 to 2.40;
   up to 6-8 on agentic repetition). Score drafts by path frequency, adaptive length.
3. Tree of 2-4 suffix candidates per position, only after step 2; cost of N=16
   verify must be measured (+19-77% on GPU, unmeasured on A78).
4. Fast N=4-16 dotprod kernels using all 8 cores (A55 included) to keep verify
   cost near one token; sweep thread pinning.
5. MTP head as a fallback drafter only when the suffix score is low (adaptive);
   the head predicts t+2, so a chain beyond 1 token loses acceptance fast.
6. GPU co-execution of the verify batch: only if the Adreno 642L adds bandwidth-
   free compute; the memory bus is shared, so expect small gains.
7. Not recommended: layer skipping, EAGLE/Medusa heads (no trained head, training
   is out of scope), T-MAC at 4 bit (no verified gain for N>1).

Open questions: acceptance of suffix drafts on our real chat logs (measure
offline by replay as the WebGPU paper does); whether Qwen3.5 GDN state snapshots
make chained N=8 verify cheaper than 8 plain steps on the phone.
