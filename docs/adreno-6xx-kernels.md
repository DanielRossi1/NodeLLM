# Adreno 6xx GPU kernels for LLM inference: research (2026-12-03)

Scope: can the Adreno 642L of the SM-A528B (Snapdragon 778G, LPDDR4X, OpenCL E031.38) beat the CPU for
Qwen3.5-2B Q4_K_M? Web research only; nothing was run on the phone.
Tags: **[D]** measured here (docs/gpu-acceleration.md), **[M]** third-party measurement, **[V]** vendor or author
claim, **[I]** inference, **[?]** not found. Searches were done 2026-12-03; fetch failures are listed in REPORT.md.

## 1. Verdict

1. **Decode cannot be won on the GPU.** Decode is bound by DRAM reads. Our GPU and CPU both read 15.5-15.8 GB/s [D];
   LPDDR4X on the 778G's 2x16-bit bus peaks near 17.1 GB/s [I from spec pages], so both sit at about 91% of peak.
   Every independent table shows GPU decode at 0.54-0.95x CPU, even on flagships (section 2).
2. **Prefill is the only GPU target, and only with new kernels.** Stock upstream kernels reach 42 t/s against CPU
   97 t/s [D]. Our own int8 Q4_0 GEMM prototype reaches 302-323 GOP/s [D] against 270-365 GOP/s the CPU sustains
   [D]: parity at best. Winning needs about 600+ GOP/s (44% of the 1370 GOP/s peak) [I].
3. **No engine publishes numbers for Adreno 642L/650/660 LLM decode or prefill.** The one 642L figure is a
   Qualcomm author's, on possibly different silicon (section 2). Do not expect a drop-in engine to beat the CPU.
4. **Driver changes buy little.** The blob is already V@0530.58 (2025-09-12) and decode is DRAM-bound.

## 2. Engines (6xx evidence only; flagship data marked as such)

| Engine | License | Adreno 6xx LLM data | Notes |
|---|---|---|---|
| llama.cpp OpenCL (Qualcomm-led) | MIT | **[V]** PR #26436: 642L, Qwen3-0.6B Q4_0 pp128 about 62 vs 34.2 t/s CPU, decode below CPU, 909/919 MUL_MAT pass | OPENCL.md: "A6x with recent driver and compiler supported, usually IoT; phones likely not" |
| MNN (OpenCL) | Apache-2.0 | **[?]** none. Paper is Xiaomi 14 (A750) only | Qwen3.5 listed 2026-03-05; Gated DeltaNet support not stated |
| MLC-LLM / TVM OpenCL | Apache-2.0 [I, not fetched] | **[?]** none for 865/888/778G | Qualcomm engineers maintain the Adreno target |
| mllm | MIT | **[?]** none; Adreno not named, tested on 8 Elite | OpenCL GPU listed, NPU is the focus |
| PowerInfer-2 | **[?]** license unverified | **[?]** | OnePlus 12 / Ace 2 only; needs root-level APIs (mlock) |
| ncnn Vulkan | BSD-3 [I] | **[?]** CNN benchmarks only | no LLM table found |
| ExecuTorch Vulkan | BSD [I] | **[?]** A840 only | decode 0.86x CPU, prefill 2.7x (Qwen3-0.6B) [M, issue #1478] |
| LiteRT-LM / MediaPipe | Apache-2.0 [I] | **[?]** S24/S26 tables, GPU unnamed | MediaPipe LLM API deprecated on Android; no 6xx claim |
| ORT / QNN / Genie | proprietary SDK | **[?]** | LLM support list starts at SM7550 and SM8550; 778G absent |

Flagship ratios (for scale, not for our SoC):
- A840 Xiaomi 17: GPU prefill 1.4-3.1x CPU, decode 0.6-0.8x [M, arXiv 2607.05475, llama.cpp, MNN, MLC].
- A740 Qwen3.5-2B plain decode 12.59 t/s on GPU [M, tetherto/qvac-fabric-llm.cpp PR 370]; with MTP
  speculation n_max 3: 1.12x. Our CPU decode on the 778G is 12.1 t/s [D], so even a tuned A740 GPU is at that level.
- A730 llama.cpp OpenCL Llama-3.2-1B Q4_0: 1.65 t/s vs 12.0 CPU [M, community table via search snippet].
- A740 Qwen3-1.7B Q8_0: 20.2 vs 13.1 t/s CPU [M, Sophia-Thickums/adreno-llm].
- A830 Turnip llama.cpp Vulkan 7B Q4_K_M: pp +23%, tg -6% vs CPU [M, ArborPopuli/termux-harness].

## 3. Which engine fits a no-GPL APK
All rows above are permissive (MIT/Apache/BSD) except unverified PowerInfer-2 and the proprietary QNN/Genie SDKs.
llama.cpp, MNN, mllm, TVM/MLC can all ship. Qualcomm's binary Adreno kernel library has its own license
(`LICENSE-adreno-opencl-kernels.txt`) and targets X2 GPUs only [V, OPENCL.md]: not usable on A642L.

## 4. Low-level routes

**Turnip + libadrenotools.** Turnip is Mesa's Vulkan 1.3 driver for Adreno 6xx (MIT) [V, docs.mesa3d.org];
libadrenotools (BSD-2) loads replacement Adreno drivers without root, Android 9+, arm64, per-app integration
[V, README]. Found: no 642L report, no compute-correctness report, no llama.cpp/ncnn run on any 6xx.
Turnip's integer dot (dp4acc) was added for newer generations [V, Mesa commit 2022-01]; whether a6xx has it is [?].
Turnip reports `matrix cores: none`, `int dot: 0` on A830, so ggml falls back to scalar shaders [M]. Expect parity
with a fixed Vulkan path at best, not a speed-up. Risk: loader breakage on Android 17 / LineageOS is untested [?].

**Tricks that Qualcomm and others report (vendor or author claims, none measured on 6xx):**
- Image-backed weights for hot GEMV (RGBA image reads, 128 bits per work item, weights tiled lp=32) [V, MNN-LLM
  paper; IWOCL 2026 slide "image / texture-backed weights"]. No source compares image and buffer bandwidth on A6xx.
- Flatten quantized structs into separate planes (SoA); split-K for decode GEMV; half4/half8 loads [V, IWOCL 2026].
- Avoid runtime integer division in kernels (20-50x slower), no `fma()` when CL_FP_FMA is absent (40.6 ms to
  1.0 ms), one program per kernel variant (1.3-1.8x) [M, qvac PR 370 on A740 compiler E031.41].
- K-quant GEMV is about 25% slower than Q4_0/Q8_0 on Adreno because 6-bit scales are decoded in the hot loop [M,
  qualcomm/GenieX issue 1225, X2 Plus]. Repack scales to fp16 planes (about 0.6 extra bit/weight) [proposal].
- `cl_qcom_reqd_sub_group_size`, `cl_qcom_recordable_queues`, `cl_qcom_priority_hint`, `cl_qcom_perf_hint`,
  `cl_qcom_subgroup_shuffle`, `cl_qcom_dot_product8` are listed on an A730 [M, clinfo gist]; check ours with clinfo.
- Recordable queues: up to about 10% on selected large MoE models [V, IWOCL 2026]. Decode here is 140 ms/token
  with GPU 94.8% busy [D], so launch overhead is not the bottleneck.
- ir3 ISA: waves of 64 or 128, 16-bit "half" GPRs overlap full GPRs on a6xx+, GPR space is shared between waves
  so register pressure limits occupancy [V, XDC 2025 ir3 talk; Mesa ir3 notes]. No public A6xx GEMM guide found.
- `cl_qcom_ml_ops` offers FC/conv ops from Adreno 660 up, fp16/fp32 [V, Qualcomm blog 2021]; usefulness for quantized
  LLM GEMM is [?].

## 5. GPU memory bandwidth versus CPU
- Same DRAM, same controller: Qualcomm says Adreno shares memory bandwidth with the CPU [V].
- Flagship A830: cache-resident GPU buffers 590-610 GB/s vs CPU 480-536; in DRAM both converge to 57-60 GB/s,
  GPU latency 380 ns at 64 MB [M, arXiv 2607.05475].
- Adreno 640: main memory just under 30 GB/s, SLC about 40 GB/s [M, Chips and Cheese]. Our 642L reads 15.6 GB/s [D].
- Texture/UBWC compression applies to image data written by GPU or display paths; no source shows it raising
  read bandwidth for static weights, and quantized weights are already incompressible [I].
- A smaller footprint is the only lever: Q4_0/IQ4_NL (+6% decode [D]), KV quantization [V, IWOCL 2026].

## 6. System driver and clocks (LineageOS)
- User-mode Adreno blobs are precompiled and cannot be rebuilt; KGSL is the kernel half [V, Qualcomm docs].
  A newer blob would need a matching KGSL kernel; ours (2025-09) is already recent [D].
- A real driver regression exists: an X2 driver update cut OpenCL decode 69-87% [M, wccftech]; blob swaps can
  also break Vulkan on LineageOS [M, issue 3906]. Risk is bricking GPU compute for the whole app fleet.
- App-only alternative: `cl_qcom_perf_hint` (HIGH/NORMAL/LOW) and `cl_qcom_priority_hint` need no root [V, Khronos].
  Effect of HIGH on 6xx clocks is [?]. Frequency floors via KGSL sysfs need root [I]; gain is small for a DRAM-bound decode.

## 7. Ranked recommendation for this device
1. **Keep CPU decode; spend effort on bytes per token** (Q4_0/IQ4_NL, KV quantization, depth-aware FA policy).
   Expected: single-digit percent, measured quickly [D baselines exist].
2. **Own prefill kernels, image-backed Q4_0 weights, int8 `qcom_dot8_acc`, SoA scales, fp16 accumulators where safe.**
   Target 600+ GOP/s; success gate is GPU prefill at least 1.5x CPU (145 t/s) in app-like KV, otherwise stop.
   Optional: split rows between CPU and GPU in prefill only (sum of rates, shared DRAM).
3. **Cheap probes: perf_hint/priority_hint, recordable queue for the prefill graph.** Hours of work, <=10% expected.
4. Turnip route: only if a standalone ggml-vulkan RMS_NORM test passes under libadrenotools; no speed-up expected.
5. System driver changes: do not pursue.

## 8. Sources
- llama.cpp OpenCL doc: https://raw.githubusercontent.com/ggml-org/llama.cpp/HEAD/docs/backend/OPENCL.md
- PR 26436 (A6x, 642L): https://github.com/ggml-org/llama.cpp/pull/26436 ; xmem GEMM PR 22755 (A83x/A84x/X2 only)
- Qualcomm IWOCL 2026 talk: https://www.iwocl.org/wp-content/uploads/IWOCL-2026-Wang-Llamacpp.pdf
- MNN-LLM paper: https://arxiv.org/html/2506.10443v1 ; MNN: https://github.com/alibaba/MNN
- NPU/GPU study: https://www.alphaxiv.org/abs/2607.05475 ; mllm: https://github.com/UbiquitousLearning/mllm
- ExecuTorch Vulkan: https://github.com/software-mansion/react-native-executorch/issues/1478
- qvac fork PR 370: https://github.com/tetherto/qvac-fabric-llm.cpp/pull/370 ; GenieX 1225: https://github.com/qualcomm/GenieX/issues/1225
- A740 field report: https://github.com/Sophia-Thickums/adreno-llm ; A830 Turnip: https://github.com/ArborPopuli/termux-harness
- libadrenotools: https://github.com/bylaws/libadrenotools ; Turnip: https://docs.mesa3d.org/drivers/freedreno.html
- Turnip dot product commit: https://lists.freedesktop.org/archives/mesa-commit/2022-January/127839.html
- A730 clinfo: https://gist.github.com/woachk/9a0c542a946e4d2838564f104e0833d7
- perf hint spec: https://registry.khronos.org/OpenCL/extensions/qcom/cl_qcom_perf_hint.html
- ir3 talk: https://indico.freedesktop.org/event/10/contributions/422/attachments/244/330/ir3.pdf
- Chips and Cheese 855: https://old.chipsandcheese.com/2024/05/01/inside-snapdragon-855s-igpu/
- ML ops blog: https://www.qualcomm.com/developer/blog/2021/05/accelerate-your-models-our-opencl-ml-sdk
- LiteRT-LM tables: https://developers.googleblog.com/blazing-fast-on-device-genai-with-litert-lm/
- QAIRT notes: https://docs.qualcomm.com/doc/KBA-250421151446/KBA-250421151446_REV_1_QAIRT_2_33_0_Partner_Release_Notes.pdf
- Driver regression: https://wccftech.com/snapdragon-x2-elite-users-report-up-to-87-slower-llm-performance-after-adreno-driver-update/
- Memory spec: https://www.cnx-software.com/2021/05/20/snapdragon-778g-5g-soc-to-power-high-tier-smartphones-with-up-to-16gb-lpddr5/
