# GPU acceleration and storage streaming: research and device results

Date: 2026-12-02. llama.cpp pin `8bb3cf0d` (upstream, 2026-10-12). Reference device: Samsung SM-A528B
(Snapdragon 778G: 4x Cortex-A78 @ 2.4 GHz + 4x Cortex-A55 @ 1.8 GHz, dotprod/fp16, no i8mm; Adreno 642L;
Hexagon 770 = V68; 5.2 GiB RAM; UFS 2.2). Build reports `ro.build.version.release=17` (SDK 37), kernel
5.4.302. Adreno driver `V@0530.58` (2025-09-12), OpenCL compiler `E031.38.01.08`, Vulkan device API 1.1.128.

Evidence tags: **[D]** measured on the reference device in this round; **[M]** measured by a third party
(source given); **[V]** vendor or author claim; **[I]** inference. Sources older than 12 months are marked *(old)*.

## 1. Summary and recommendation

1. **On the Adreno 642L, stock llama.cpp OpenCL kernels are slower than the CPU, but the hardware is not** [D].
   Corrected 2026-12-02: the first GPU figures were taken with `llama-bench`, whose prefill test sizes the KV cache to
   the prompt; that layout disables the Adreno KQV kernel. With an app-like 4096-token cache (section 4) Qwen3-0.6B
   prefill rises from 37 to 130-144 t/s, Qwen3.5-2B from 36 to 42 t/s; the CPU is still faster (241 and 97 t/s).
   Measured peaks: GPU fp32 387 GFLOP/s, fp16 918 GFLOP/s, int8 (`qcom_dot8_acc`) 1370 GOP/s, against about
   270-365 GOP/s that the CPU sustains in prefill. Decode is memory-bound for both: GPU and CPU read at about
   15.6 GB/s. Vulkan with the stock driver is numerically wrong. Hexagon V68 has no llama.cpp backend. Work on our
   own A6x kernels is in progress (section 4); the app keeps the CPU path until a GPU path is measured faster.
2. **The largest latency win found is on the CPU: disable flash attention for unquantized KV caches** [D].
   llama.cpp's `AUTO` turned it on for the CPU backend, which cost 12% prefill at depth 0, 19% at depth 4096,
   35% at depth 8192, and up to 17% decode. Fixed in the app (`native/flash-attention-policy.hpp`), host test added.
   With the fix, the app's new per-prompt log line shows Qwen3.5-2B prefill at 62–67 t/s in real chats at 1.2–2K
   tokens of context, against about 50 t/s reported before [D].
3. Q4_0 gives +25% prefill but doubles the KL divergence of Q4_K_M. IQ4_NL gives +15% prefill and +6% decode with a
   KLD close to Q4_K_M [D, section 3]. The app ships no recommendations; a measured per-device ranking of downloaded
   variants could show both speed and quality.
4. **Widest device coverage for a GPU path: llama.cpp OpenCL on Adreno 7xx/8xx**, gated by a per-device self-test.
   Independent flagship data shows 2.1-3.4x CPU prefill and 0.54-0.95x CPU decode [M, arXiv 2607.05475]. So the
   GPU should be used for prefill only. Not verifiable on the reference device.
5. **Storage streaming is bounded by flash bandwidth, not compute.** A GPU does not raise decode speed for models
   larger than RAM. The realistic >RAM path is small MoE models with an expert cache (section 6).

## 2. Backend landscape (pin and upstream, 2026-12)

| Backend | Mobile targets | Qwen3.5 ops (GDN, SSM_CONV) | Quant types | Status on 642L |
|---|---|---|---|---|
| OpenCL (Qualcomm-maintained) | Adreno 750/810/830/840/X1/X2 documented; A6x "likely not supported" in docs, accepted by code | yes (GDN since PR #23312) | Q4_0, Q4_1, Q5_0/1, Q8_0, Q4_K, Q5_K, Q6_K, MXFP4, IQ4_NL | runs only with open PR #30185 plus two new fixes (section 4) [D] |
| Vulkan | any Vulkan >= 1.2 instance with 16-bit storage; Adreno coopmat tuning only with `VK_QCOM_cooperative_matrix_conversion` (PR #29328) | yes | K-quants, legacy quants | null-pointer crash, then wrong results (section 4) [D] |
| Hexagon (HTP) | skels for V73/V75/V79/V81 (V85 on master); V68 capped to V73 | yes | Q4_0, Q8_0, K-quants, MXFP4 | not usable: V68 [S: `ggml-hexagon/CMakeLists.txt`] |
| CPU | all arm64 | yes (fused GDN) | all; repack for Q4_0, Q4_K, Q5_K, Q6_K, Q8_0, IQ4_NL on dotprod | reference path |
| BLAS (ggml-blas: ArmPL, BLIS, OpenBLAS) | any, through a host BLAS library | F32 matrix products only | F32 only | not adopted: decode and speculative verification run quantized GEMV/GEMM on the repacked NEON kernels, which BLAS does not replace; ArmPL targets Neoverse server cores, not Cortex-A phones |

Other runtimes, as evidence only (switching would lose GGUF and buys no GPU prefill over llama.cpp OpenCL):
- **MNN GPU:** 1.05-1.6x CPU prefill on Snapdragon 8 Gen 3 / 8 Elite.
- **MLC GPU:** 2-15x slower than llama.cpp GPU.
- **NPU paths** (Genie, mllm-QNN): 700-2300 t/s prefill, but only on Hexagon V73+.

These figures come from [M, arXiv 2607.05475]. The only GPU datapoint for Qwen3.5-2B is LiteRT-LM on a Galaxy S26:
GPU prefill is 0.54x the CPU, decode 0.84x [V, huggingface.co/litert-community/Qwen3.5-2B].
Qwen3.5-2B on Hexagon V75/V81 gets 7-9x CPU prefill but no decode gain [M, llama.cpp issue #32994].

## 3. Device measurements (CPU)

All with `llama-bench`, 4 threads, pinned build, `GGML_CPU_ALL_VARIANTS` (variant `android_armv8.2_2`),
Qwen3.5-2B from `unsloth/Qwen3.5-2B-GGUF` @ `f6d5376b`. The repetitions agreed within ±2% unless noted.

| Configuration | pp512 t/s | tg t/s |
|---|---|---|
| Q4_K_M, repack off | 33.9 | — |
| Q4_K_M, repack on (default), ubatch 512 | 70.8 | 10.4 |
| Q4_K_M, ubatch 256 / 128 | 67.8 / 68.3 | — |
| Q4_K_M, threads pinned to big cores (`-C 0xF0`) | 70.3 (no change) | 10.4 (no change) |
| Q4_0 (official file, same revision) | 85.7 | 10.9 |

Speed and quality of the 4-bit variants:
- Official files from the same revision; 4 threads, ubatch 256, FA off.
- KL divergence measured on the device against the Q6_K file of the same revision, with `llama-perplexity
  --kl-divergence`: 6 chunks of 512 tokens of mixed English/Italian technical text from this repository's docs.
- A reference closer to BF16 and a larger corpus would tighten these figures.

| Variant | pp512 t/s | tg64 t/s | PPL ratio vs Q6_K | mean KLD | 99% KLD | same top token |
|---|---|---|---|---|---|---|
| Q4_K_M | 69.9 | 10.3 | 1.024 ± 0.007 | 0.031 | 0.186 | 91.2% |
| IQ4_NL | 80.2 | 10.9 | 1.017 ± 0.008 | 0.039 | 0.222 | 90.1% |
| Q4_0 | 87.7 | 10.9 | 1.039 ± 0.010 | 0.061 | 0.343 | 88.3% |

IQ4_NL keeps most of Q4_0's speed gain (+15% prompt) with a KLD close to Q4_K_M. Q4_0 doubles the KLD.

Flash attention on the CPU, Q4_K_M, ubatch 256 (FA off / on):

| Depth | pp512 off | pp512 on | tg off | tg on |
|---|---|---|---|---|
| 0 | 69.7 | 61.5 | 10.3 | 10.4 |
| 2048 | 61.3 | 52.8 | 10.1 | 9.7 |
| 4096 | 56.3 | 45.7 | 9.8 | 8.9 |
| 8192 | 49.3 | 36.5 | 9.1 | 7.8 |

The memory cost of FA off is small. The compute buffer is 262.5 → 269.5 MiB at a 16K context and 268.5 → 303.0 MiB at
32K (ubatch 256) [D]. The streamed-batch planner (`engine-memory.cpp`) already assumed FA off for F16.

## 4. Device measurements (GPU) and bugs found

**OpenCL.** The four builds and their results:
- The **pinned build** fails at kernel compile (`err=-6`), as PR #30185 describes.
- **With #30185** hand-ported (`GGML_OPENCL_SPLIT_PROGRAMS`), the backend initialises.
- **New bug 1:** `kernel_gated_delta_net` reduces with `qcom_sub_group_shuffle_xor` and gives wrong results on
  E031.38: 22/36 `test-backend-ops` cases pass, NMSE up to 1.5e-2. With the local-memory reduction all 36 pass.
  The fix gates the shuffle on E031 >= 45 (the same gate llama.cpp uses for its q6_K workaround), with the override
  `GGML_OPENCL_GDN_QCOM_SHUFFLE`.
- **New bug 2:** `kernel_gemv_noshuffle_q6_K_f32_o4_global` (Q6_K output head, vocabulary 248,320) is enqueued with a
  fixed 64x4 work-group. The compiler caps that kernel at 128 → `CL_INVALID_WORK_GROUP_SIZE` and an abort on the
  first decode. The fix checks `CL_KERNEL_WORK_GROUP_SIZE` and falls back to the next GEMV variant.

Rest of the full `test-backend-ops` (6656 OK):
- Marginal NMSE failures (2-4e-7 against a 1e-7 threshold) in ROPE, SET_ROWS, DIV and IM2COL.
- Real failures in fused `ADD_{SILU,SIGMOID,SOFTPLUS}_MUL` with the `rep_ne0` layout and in CLAMP on views.
- An assert on CUMSUM with 242,004-element rows: our port of #30185 omitted its `supports_op` limit.

Speed (fixed build, `-ngl 99`):

| Model | best pp512 t/s | tg t/s | CPU pp512 / tg |
|---|---|---|---|
| Q4_K_M | 29.1 (ubatch 256, FA on) | 5.5 | 70.8 / 10.4 |
| Q4_0 | 39.2 | 5.1 | 85.7 / 10.9 |

Profile, Q4_K_M prefill (`GGML_OPENCL_PROFILING`):
- quantized GEMM (`q4_k`, `q5_k`, `q6_K`, `q8_0`): 73% of GPU time;
- `gated_delta_net`: 22%;
- everything else: under 5%.

Without `cl_khr_integer_dot_product` the 642L GEMM runs at about 150 GFLOP/s [I], and closing the 2x gap to the CPU
would require new A6x kernels. Not pursued. The only published 642L figure (Qwen3-0.6B Q4_0, 1.8x CPU prefill
[M, PR #26436, Qualcomm author]) was not reproduced for Qwen3.5-2B.

**Vulkan** (stock driver, device API 1.1.128, fp16 yes, int-dot no, matrix cores no):
- **New bug 3:** ggml-vulkan treats Vulkan 1.2 features reported in `VkPhysicalDeviceVulkan12Features` as core.
  On a 1.1 device `vkGetBufferDeviceAddress` is not loaded, so the first buffer allocation calls through a null
  pointer (SIGSEGV).
- Patch (+38 lines): enable `VK_KHR_timeline_semaphore`, plus `VK_KHR_buffer_device_address` and
  `VK_KHR_vulkan_memory_model` when present, otherwise drop the optional feature; then re-init the dispatcher on the
  device.
- After the patch, RMS_NORM gives NMSE ≈ 1 followed by `VK_ERROR_DEVICE_LOST`, with or without `GGML_VK_DISABLE_F16`,
  `_FUSION` or `_ASYNC`. The stock Adreno 6xx Vulkan driver is not usable for ggml compute. Turnip via libadrenotools
  (BSD-2) is the only remaining Vulkan route on A6xx. It has no published same-phone comparison, and the only
  measurement (Adreno 830, Turnip) is pp +23% / tg -6% vs CPU [M, github.com/ArborPopuli/termux-harness]. Not pursued.

**Follow-up, 2026-12-02** [D] (app-like 4096 KV via the `LLAMA_BENCH_MIN_CTX` bench patch):

| Model, pure Q4_0 | GPU pp512 / tg | CPU pp512 / tg |
|---|---|---|
| Qwen3-0.6B | 130 (FA off), 144 (FA on) / 12.7 | 241 / 34.2 |
| Qwen3.5-2B | 42 / 7.3 | 97 / 12.1 |

- Hardware peaks (microbenchmarks): fp32 387 GFLOP/s, fp16 918 GFLOP/s, int8 `qcom_dot8_acc` 1370 GOP/s,
  read bandwidth 15.6 GB/s (CPU 15.5-15.8 GB/s with 2-4 threads).
- `cl_qcom_dot_product8` is exposed (needs `-cl-std=CL2.0`): `qcom_dot8_acc(a, b, acc)` treats `a` as signed and
  `b` as unsigned bytes. llama.cpp only enables its int8 kernels with `cl_khr_integer_dot_product`. An exact
  emulation (`su(a,b) - 256*su(a, signbits(b))`) passes all 1736 MUL_MAT tests, but the upstream int8 GEMMs (tuned
  for A7x/X-series) run at half the speed of the fp16 path here.
- Own int8 Q4_0 GEMM prototype (standalone harness): 302-323 GOP/s across the model's shapes, 1.4-1.5x the
  stock fp16 kernel, fp32 accumulation (max abs error 0.004 vs a double reference). It needs its own weight layout:
  on the stock noshuffle layout it reaches only 82 GOP/s.
- **New bug 4 (compiler):** E031.38 miscompiles `u = (u | (u << 8)) & 0x00FF00FF; w = (u | (u << 4)) & 0x0F0F0F0F`
  (nibble-to-byte expansion): half the bytes come out zero. The four-mask form is correct.
- Decode profile (Qwen3.5-2B, GPU busy 132.7 of 140 ms/token): Q4_0 GEMV 86 ms (11.6 GB/s), `GET_ROWS` of the
  recurrent state 18 ms, state copies 10 ms, `GATED_DELTA_NET` 11 ms. With flash attention on, OpenCL has no
  head-dim-256 kernel and FA runs on the CPU (61% of decode time).

Bugs 1-3 are candidates for upstream reports; filing them is an outward action that awaits the owner's approval.

### 4.1 Low-level decode work (2026-12-03, verified on phone, not integrated)

Patch staged in `build/x10/gpu-lowlevel/opencl-lowlevel.patch` (on top of the gpu-bench tree with PR #30185; not in
`native/patches`, which applies to the bare pin). Same-session llama-bench, Qwen3.5-2B Q4_0, ctx 4096:

| Config | pp512 t/s | tg64 t/s |
| --- | --- | --- |
| Stock GPU | 41.3 | 6.31 |
| Patched default: recurrent state in place, strided conv-state copy, GDN one column per subgroup | 41.4 | 8.51 |
| Patched + `GGML_OPENCL_Q40_PLANAR=1` (int8 dot8 GEMV, image weights) | 27.3 | 9.13 |
| CPU, 4 threads | 93.3 | 11.96 |

- Correctness: greedy 64 tokens identical CPU/stock/patched; planar KLD vs CPU 0.00105 (stock GPU 0.00522);
  test-backend-ops MUL_MAT, GATED_DELTA_NET, CPY, GET_ROWS all pass.
- Per token: state copies 27 -> 0.7 ms, GDN 10.6 -> 5.9 ms, Q4_0 GEMV 85 -> 80 ms in-graph with planar (harness:
  15.0-15.7 GB/s, read floor 15.7 GB/s). Disassembly: the stock GEMV is issue-bound (about 1050 slots per 2 KiB).
- Planar stays opt-in because its batched GEMM halves prefill; a tiled int8 GEMM is still missing. Q4_K planar
  reaches 15 GB/s in the harness (not integrated); Q6_K only 7-9 GB/s.
- Ceiling: with every item at its floor GPU decode is about 12-13 t/s, parity with the CPU, because both share the
  same DRAM bandwidth. The GPU does not beat the CPU for decode on this device.

## 5. Integration plan (for devices where the self-test passes)

**Implemented 3 December 2026** (master choice CPU/GPU, self-test, fallback): see [inference-device.md](inference-device.md). Differences from this plan: the gate is a CPU-vs-GPU agreement and speed check in the app (not a 1.2x prefill rule), the GPU serves the whole model when selected, and the user, not the node, decides.

1. **Build.** Add `-DGGML_OPENCL=ON -DGGML_OPENCL_EMBED_KERNELS=ON -DGGML_OPENCL_USE_ADRENO_KERNELS=ON
   -DGGML_OPENCL_TARGET_VERSION=200` to `native/CMakeLists.txt`.
   - The app already uses `GGML_BACKEND_DL`, so `libggml-opencl.so` is loaded only if present and
     `libOpenCL.so` resolves.
   - Link against the Khronos ICD loader stub (Apache-2.0) and never ship it.
   - Expected APK growth: about 9 MB per ABI [D: 9.0 MB library].
2. **Patches** in `native/patches/`:
   - #30185 port: about 860 diff lines, to drop at the next pin bump once merged upstream;
   - GDN shuffle gate: about 15 lines;
   - Q6_K work-group fallback: about 20 lines;
   - optionally #26437 (driver threads off the LITTLE cores; reported decode 7.6 → 16.7 t/s on a 642L [M]).
3. **Manifest.** Add `<uses-native-library android:name="libOpenCL.so" android:required="false"/>`. The reference
   device lists it in `/vendor/etc/public.libraries.txt` [D].
4. **Runtime probe**, in a child process or a background job, keyed by device fingerprint, driver version, app build
   and model SHA:
   - `test-backend-ops`-style checks of MUL_MAT, GATED_DELTA_NET, SSM_CONV, RMS_NORM and GET_ROWS on the model's
     shapes;
   - greedy-token parity with the CPU on 64 tokens;
   - pp/tg micro-benchmark with warm-up and median, under the existing thermal gate.
   Enable the GPU only above 1.2x CPU prefill, and for prefill only. Decode stays on the CPU everywhere measured.
   Cache the decision atomically, like `TuningCache`, and fall back to the CPU permanently on any error.
5. **Kernel cache.** Set `GGML_OPENCL_KERNEL_CACHE_DIR` to the app's cache directory; the first compile otherwise
   costs tens of seconds.
6. **Memory.** OpenCL copies weights into device buffers (no mmap, `buffer_from_host_ptr=false`), so resident RAM
   grows by the weight size. The planner must count that, and streaming stays CPU-only.

## 6. Storage streaming

The decode ceiling is `1 / ((model_bytes − resident_bytes) / read_bandwidth)` [I]. UFS 2.2 reads at about
0.8 GB/s sequential on the reference device (a `dd` that may include page cache).

| Case | UFS 2.2 | UFS 3.1 (~2 GB/s) | UFS 4.0 (~4 GB/s) |
|---|---|---|---|
| dense 4B Q4_K_M, 1 GB resident | 0.53 t/s | 1.3 | 2.7 |
| dense 8B Q4_K_M, 2 GB resident | 0.28 t/s | 0.7 | 1.4 |
| Qwen3-30B-A3B (~1.1 GB experts/token), 50% cache hits | 1.5 t/s | 3.7 | compute-bound |
| OLMoE-1B-7B (0.48 GB experts/token), 50% hits | 3.3 t/s | 8.3 | compute-bound |

Prefill reads each weight once per ubatch and is compute-bound when reads overlap compute. Today the mmap fault path
serialises them: Qwen3.5-4B Q4_K_M prefilled at 4.2 t/s, against about 12-15 t/s expected [I].

Zero-copy of file-backed mmap pages into an Adreno GPU is not viable [I]:
- the Qualcomm host-pointer extensions import ION, dma-buf or AHardwareBuffer memory, not page-cache pages;
- llama.cpp OpenCL reports `buffer_from_host_ptr=false` [S].

The GPU-compatible form is `pread` into dma-buf-backed ring slots, which only pays after a GPU prefill win.

Ordered plan:
1. Done [D]. Cold sequential reads of the Qwen3.5-4B file (`storage-bench`, page cache dropped with
   `POSIX_FADV_DONTNEED`):
   - one thread: 772–907 MiB/s for 128 KiB to 16 MiB blocks;
   - two concurrent readers: 425 + 435 MiB/s, so no aggregate gain.
   One sequential reader already saturates UFS 2.2, so 0.8 GB/s is the real ceiling for dense streaming here.
2. Keep explicit `pread` in the existing ring and overlap it with compute. It recovers the gap between the mmap fault
   path (0.46 GB/s measured) and 0.8 GB/s, up to ~1.7x on dense decode [I]. Extra reader threads pay off only for
   scattered reads, such as MoE experts, and on faster UFS; `O_DIRECT` remains to probe.
3. Prefer Q4 over Q8 and raise the resident share. The largest single lever, configuration only.
4. MoE expert cache with temporal prefetch and a routing-trace recorder. Small MoE GGUFs with an arch at the pin:
   LFM2.5-8B-A1B, Granite-4.0-H-Tiny, OLMoE, Ling-mini-2.0. Check licences before any use.
5. Speculative decoding with a resident draft model: x1.65-3.4 per weight sweep, depending on acceptance [I].

Not recommended:
- `io_uring`: blocked for apps by seccomp and SELinux [V, Google, 2023];
- `MADV_POPULATE_READ`: needs Linux 5.14, this kernel is 5.4;
- neuron-sparsity schemes (PowerInfer-2, LLM in a Flash): they need sparsified models.

## 7. Validation protocol

- **Operator level:** `test-backend-ops -b <backend> -o <OP>` on the device. Gate on the ops the model's graph uses
  and on its shapes, not on the full suite: the full suite has known marginal failures (section 4).
- **Model level:** greedy-token parity with the CPU on fixed prompts, and `llama-perplexity --kl-divergence` against
  CPU logits saved on the same device. Quantization choices also need a KLD comparison, which is not done yet.
- **Speed:**
  - `llama-bench` with at least 2 repetitions;
  - one configuration at a time: no concurrent GPU or CPU jobs, which polluted one early run of this round;
  - depth sweeps (`-d`), because attention cost dominates long chats;
  - thermal zones logged before and after.

## 8. Sources

- llama.cpp:
  - OpenCL backend docs: `docs/backend/OPENCL.md` at the pin.
  - OpenCL PRs: #30185 (split programs, open), #26437 (driver thread pinning, open), #26436 and #26476 (Adreno 642L
    test tables, Qualcomm authors), #23312 (OpenCL GDN).
  - Vulkan: PR #29328 (Adreno coopmat), issue #20603 (Qwen3.5 on Adreno 740 Vulkan).
  - Hexagon: issue #32994; PR #17394 (V68/V69, 2025-11) *(old)*.
  - CPU repack gains on Cortex-A76: PRs #17494 and #19360.
- Papers:
  - arXiv 2607.05475, "Is Your NPU Ready for LLMs?" (2026-07): same-device CPU/GPU/NPU tables on Snapdragon 8 Gen 3
    to 8 Elite Gen 5.
  - arXiv 2605.27435 (2026); arXiv 2410.03613 *(old)*; PowerInfer-2, arXiv 2406.06282 *(old)*.
- Qualcomm: QAIRT/QNN SoC-to-Hexagon table, https://qairt-2-44-docs.pages.dev/QNN/general/overview; IWOCL 2025
  llama.cpp backend update *(old)*.
- Android linker namespaces and `uses-native-library`: https://source.android.com/docs/core/config/namespaces_libraries
- Turnip conformance on Android (Collabora, 2026-09):
  https://www.collabora.com/news-and-blog/news-and-events/mesa-on-android-how-we-brought-turnip,-skiavk,-and-cuttlefish-to-ci.html
- libadrenotools (BSD-2): https://github.com/bylaws/libadrenotools
- io_uring restriction on Android: https://www.phoronix.com/news/Google-Restricting-IO_uring
