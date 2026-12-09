# Single-chat decode speed: limits, levers and results (December 2026)

Target device: Samsung SM-A528B (Snapdragon 778G: 1x A78 2.4 GHz + 3x A78 + 4x A55, ARMv8.2 dotprod, no i8mm/SVE,
Adreno 642L, Hexagon V68, LPDDR4X-4266 on a 2x16-bit bus, 17.06 GB/s peak, 14-16 GB/s measured, shared by every unit). Reference model: Qwen3.5-2B Q4_K_M (hybrid
Gated DeltaNet + attention, ~1.27 GB of weights read per forward pass). Stand-in when RAM is short: limite-1b Q4_K_M.
Research survey: [speculative-decoding.md](speculative-decoding.md).

## 1. The physical bound

One forward pass streams every weight once (~1.27 GB for Qwen3.5-2B). CPU, GPU and DSP share the same DRAM, so an
accelerator does not raise the bound; the only lossless way past it for one chat is several verified tokens per pass
(speculative decoding). Speed-up = (accepted tokens per pass) / (cost of a k-token verify pass).

**Theoretical peak (calculation, not measured).** The A52s 5G reports LPDDR4X in spec databases (kimovil, nanoreview,
specdeviceinfo; one unverified comment says LPDDR5), 2 x 16-bit channels (phonedb.net, devicebeast). The downstream
device tree (kusti420/galaxy-a52s-kernel, `downstream-dt/yupik-base.dts`, `ddr-bw-opp-table`) lists the DDR frequencies
the bandwidth governor may vote: DDR type 7 (LPDDR4/4X) up to 2133 MHz = 4266 MT/s, type 8 (LPDDR5) up to 3196 MHz
(~6400 MT/s). LPDDR4X-4266 x 32 bit = 17.06 GB/s; LPDDR5-6400 x 32 bit = 25.6 GB/s (the figure in spec databases, not
applicable to LPDDR4X RAM). Qualcomm publishes no memory figures. `ro.boot.dram_info=01,08,10,6G` is undocumented;
probably Samsung vendor ID 01 and 6 GB. The DDR clock actually chosen cannot be read without root.

**Measured on the phone (2026-12-03, 256 MB buffer per unit, 5 s, 3 rounds, 32-37 C; evidence kept outside the repository).**
CPU cpu4-7 alone 14.1 GB/s (best single pass 14.8), prime core alone 13.1, 3 A78 12.8, 4 A55 11.0, all 8 cores
12.1-12.5 (worse than 4 big cores). GPU OpenCL alone 14.0-14.1 for every global size 32K..1M. **CPU and GPU together:
3.5 + 11.5 = 15.05-15.09 GB/s** (prime + GPU 14.8, 8 cores + GPU 14.5): the sum is only 7 % above either unit alone and
the GPU starves the CPU. Earlier tracks' 15.5-16.2 GB/s CPU figures were not reproduced today.

**What the limit is.** Each unit alone already reaches ~93 % of the combined ceiling, so the per-unit ports are not the
limit: the shared DRAM/interconnect is, at ~15.1 GB/s = ~88 % of the 17.06 GB/s LPDDR4X peak (a normal DRAM efficiency).
That caps a pass over 1.27 GB at ~84 ms (~12 passes/s) whatever unit does the work, and a CPU+GPU split of decode has
at most ~7 % bandwidth headroom. Caveat: the peak assumes the 2x16-bit LPDDR4X-4266 configuration; it was not read
from the phone.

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
| MTP head (Qwen3.5 NextN), full vocabulary | one step costs 0.33 of a plain step; chat x0.87; off by default until 2026-12-07 |
| MTP head, first 16384 rows (default) | one step costs 0.07; chat x1.2, code x1.5, JSON x2.0 (bench, not app) |
| Tree drafts (top-2 branches) | +1-2 % acceptance, minus a 19 MiB recurrent-state copy: net loss |

The history index is per user (`native/user-history.hpp`, keyed by the cache owner hash): draft hits are a timing
side channel, so it is never shared across users.

### 4a. Truncated MTP draft head (bench; off by default in the app since 8 Dec)

The NextN block costs almost only its tied LM head (about 417 MB of about 455 MB per step). The draft head therefore
computes the first K rows of the output matrix (`nodellm_options.mtp_draft_rows`, `llama_model_mtp_draft_rows`):
default 16384 when the model has an MTP block, 0 = full head, K = first K rows. Rows beyond K are zero-padded and the
draft argmax ignores them (`native/mtp-draft-rows.hpp`). Drafts are verified by the plain target, so the output stays
identical to plain greedy; only the acceptance rate depends on K (coverage of recorded greedy tokens: 0.87 at 16384).

Bench, not app (SM-A528B, 4 threads, plain step 113.6 ms, same-session runs, identity checked on every run):

| Prompt class | Full head | 32768 rows | 16384 rows (default) |
| --- | --- | --- | --- |
| Chat | x0.87 | x1.16-1.18 | x1.22-1.23 |
| Code | x1.03 | x1.52 | x1.52 |
| JSON | x1.58 | x2.02 | x2.00 |
| Reasoning | x1.17 | x1.53 | x1.58 |

Draft step: 36.9 ms (full), 9.9 ms (32768), 8.2 ms (16384). The app loads with MTP drafts off by default (section 8)
until the verify cost model is refit; `NativeLoadRequest.mtpDrafts = true` turns them on; the load request carries the flag, but no master UI toggle is wired yet. Host: the identity
test `native/mtp-draft-llama-tests.cpp` runs only with an MTP GGUF, which is not on the host; host coverage is the
draft-width check `native/mtp-draft-rows-tests.cpp`. Bench identity: 20 of 20 speculative runs match plain greedy
(all five prompts, four variants). The in-app Qwen3.5-2B file has no MTP block, so the app has not yet run this path.
Not measured: long contexts (beyond about 500 tokens), temperature above 0, and the app itself (bench only).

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
from speculation depending on the text, i.e. far from x10 for general chat on this device. In-app numbers are in
section 8.

## 8. In-app decode (7–8 December 2026)

The phone's app library holds two Qwen3.5-2B files. They are not the same quantization:

- `model-91320906`: 1.28 GB, Q4_K_M, about 1270 MB read per token, has an MTP block.
- `model-a2ebc5dd`: 1.57 GB, mostly Q6_K, about 1564 MB read per token, has no MTP block.

On 7 December the app ran the 1.57 GB Q6_K file and reached 9.7–10.6 t/s. That is the bytes-per-token
cost of Q6_K, not a limit of the app.

On 8 December the app ran the Q4_K_M file on the SM-A528B, 4 threads, 2048 context, 128 greedy tokens,
three prompts (chat, code, json), 1 warm-up and 3 timed runs each (report: `build/x10/spec-app/REPORT.txt`):

- MTP drafts off: 12.7–12.9 t/s. This is the in-app figure for Q4_K_M.
- MTP drafts on: 10.2–12.6 t/s, slower or equal, because the verify cost model is not calibrated.
- 6 threads: no gain (decode 12.7–13.0 t/s with MTP off, 9.5–11.5 t/s with it on). 8 threads: about 3.3 t/s,
  because the little cores stall the batch. Keep 4 threads.
- The prompt-lookup drafter was on in every run, as always in the app. The output text was identical across
  the timed runs for each prompt.

The app now loads models with MTP drafts off by default, until the verify cost model is refit on the device.
Plain decode is bounded by the weight read per token (section 1). Only verified multi-token drafts can move the
app past that bound, and their gain is not yet measured in the app.
## 9. Misure del 9 dicembre 2026 (Qwen3.5-2B Q4_K_M, SM-A528B, app, greedy)

Banco: `KnobsTask` (androidTest, `-e task knobs`), bracci alternati, preset del modello ripristinato; sul telefono, build di prova.

- **Bozze dentro il blocco di ragionamento (ora attive).** Erano spente senza una nota che ne spiegasse il motivo; il rischio
  reale era il tetto del budget: un batch accettato oltre il budget faceva chiudere `</think>` qualche token dopo (515 contro 512)
  e il testo divergeva dal decode semplice. Ora il batch è limitato ai token di ragionamento rimasti (`ReasoningBudget::left`),
  quindi la chiusura cade nello stesso punto. Effort alto, budget 512, 3 ripetizioni per braccio (CV 0,1 %):

  | Prompt | Decode senza | Decode con | Fase ragionamento | Testo |
  | --- | --- | --- | --- | --- |
  | enigma | 13,13 t/s | 15,79 t/s (+20 %) | 12,48 contro 18,56 t/s (+49 %) | identico (SHA), 512 token di ragionamento |
  | breve | 12,65 t/s | 15,65 t/s (+24 %) | 12,47 contro 15,67 t/s | identico, 512 token |
  | codice | 12,74 t/s | 12,84 t/s (+0,8 %) | 12,43 contro 12,84 t/s | identico, il modello chiude da sé a 112 token |

  Prima del limite sul budget: 16,04 t/s ma testo diverso e 515 token. Build finale (default): 15,73 t/s, stesso SHA del braccio
  senza bozze. Non misurato: streaming dei pesi, altri modelli. Caso noto: se il loop guard chiude il blocco, la chiusura attende
  lo scarico del buffer e può cadere qualche token dopo il decode semplice (solo testo già degenere).
- **Poll del pool CPU (rifiutato, nessuna modifica).** Il pool è già persistente con poll 50 nei carichi residenti
  (`ComputePool::poll_level`); la nota che citava il default di `llama_backend_init` non descrive il percorso reale.
  `NODELLM_TEST_POLL` (solo misura) confronta 50 e 0, ricarica a ogni corsa, decode di 84 s (1500 token), 2 ripetizioni:
  17,94 contro 17,98 t/s (+0,2 %, CV 0,3 %), mediana inter-token 79,8 contro 79,7 ms, testo identico; temperatura batteria
  32,6 contro 33,0 °C prima e 33,3 contro 33,5 °C dopo, zona CPU 79-81 °C in entrambi. Su un decode di 536 token: 12,51 contro
  12,48 t/s. Nessun vantaggio di velocità né di calore: resta 50.
- **ubatch 128/256/512 (rifiutato, nessuna modifica).** Carico residente, prompt di 3207 token, 3 ripetizioni, ricarica a ogni
  corsa: prefill 67,91 (128), 66,93 (256), 66,33 (512) t/s, CV 0,2-0,7 %, quindi +1,5 % e -0,9 %, sotto la soglia del 5 %.
  128 produce un testo diverso dal 256 (differisce al terzo carattere: l'ordine delle somme cambia), quindi non è lossless;
  512 è identico ma non più veloce. Il decode di 7 token è troppo corto per un confronto. Resta 256.
