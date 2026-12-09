# Inference device: CPU or GPU (master choice)

Status 3 December 2026. The master chooses where the model runs in **Administration → Inference device**. The GPU
(OpenCL, Adreno) is offered only after an on-device self-test shows it gives the same answers on this phone, driver
and model; the page shows the measured CPU and GPU speeds from that test. Anything that goes wrong falls back to the
CPU. This is a master-only setting on the native channel; clients never see or change it.

## Contract

| Item | Behaviour |
| --- | --- |
| Default | CPU. A fresh install, an upgrade and a phone without OpenCL behave exactly as before. |
| Native build | `libggml-opencl.so` is a loadable ggml module (llama.cpp OpenCL, Adreno kernels, embedded kernels, OpenCL 2.0 target). It links the Khronos ICD loader as a stub that is never packaged; the vendor `libOpenCL.so` answers at run time (`<uses-native-library android:name="libOpenCL.so" android:required="false"/>`). |
| Opened when | Only when the master asks about the GPU (Administration page, self-test, or a GPU load). CPU runs never touch the driver; they pass an explicit empty device list so a module loaded earlier is not picked up. |
| GPU load | All layers on the OpenCL device (`n_gpu_layers = -1`), CPU fallback for ops the backend does not implement. The context is allocated at load, so an init failure is a load failure. |
| Supported | Resident weights, F16 KV cache. Not supported on the GPU: storage streaming, quantized KV (needs flash attention, which has no head-dim-256 kernel here), parallel request lanes. A load that needs any of them runs on the CPU and says why. |
| Off in GPU mode | Prompt-lookup speculation, MTP drafts, the two-pass output head and per-token recurrent snapshots. Their bit-exactness against plain greedy is verified on the CPU only (`batch-invariant`, `two-pass-head` patches); nothing proves it for OpenCL arithmetic, so the GPU path stays plain greedy decode. |
| Failure | Any GPU init/load error is logged (`NodeLLM` logcat tag), stored as a failed check for this model and the same load runs again on the CPU. Status shows the active device and the reason. |
| Crash guards | A marker written before the first driver contact blocks the probe for this installed build if the previous attempt ended the app. A marker written before a GPU load keeps the GPU off for that model after a crash. A self-test record still marked "running" in a later process reads as failed. |

## Self-test

`Administration → Inference device → Run GPU self-test` (also required before the GPU button enables):

1. unloads the active model (no request may be running; it needs 60 % of free RAM or refuses without loading anything);
2. loads the model on the CPU, runs a 200-token fixed prompt twice (warm-up, then timed), greedy-decodes 32 tokens and
   keeps the first-step logits; frees it;
3. does the same on the GPU (the warm-up absorbs kernel compilation; compiled programs are cached in the app cache dir);
4. judges: no error on either side, same first token, largest first-step logit difference <= 2.0, at least 75 % of the
   32 greedy tokens equal from the start (`GpuSelfTestVerdict`);
5. stores the verdict with both speeds, keyed by SHA-256 of {GPU name, driver version, `Build.FINGERPRINT`, model
   SHA-256, installed app build}; any change of one of them makes the result invalid and the GPU unselectable again;
6. loads the model again, on the selected device (a passed test does not select the GPU by itself).

Code: `native/gpu-selftest.cpp` (no JNI, shared with the device bench `native/gpu-selftest-bench.cpp`),
`core/.../GpuSelfTest.kt`, `core/.../InferenceDevice.kt`, `android/.../GpuDevice.kt`.
Routes: `PUT /api/admin/inference-device {"device":"cpu"|"gpu"}` (GPU refused with the reason, 409),
`POST /api/admin/inference-device/selftest`; the state is the `inferenceDevice` object of `GET /api/admin/node`.

## Measured on the SM-A528B (Adreno 642L, OpenCL 2.0, compiler E031.38.01.08)

Source: the same `run_gpu_self_test` code as the app, built as `gpu-selftest-bench` and run from `/data/local/tmp`
(4 threads, ctx 512, 200-token prompt, 32 greedy tokens, F16 KV, F16 activations path of the stock kernels; planar Q4_0 off).
Free RAM before: 4.1 GB.

| Model | CPU prefill / decode t/s | GPU prefill / decode t/s | Greedy agreement | Max first-step logit diff | Verdict |
| --- | --- | --- | --- | --- | --- |
| Qwen3.5-2B Q4_K_M (`qwen35-2b-a`) | 86.4 / 9.6 | 27.6 / 6.3 | 32 / 32 | 0.61 | pass |
| Qwen3.5-2B Q4_0 (`qwen35-2b-q40pure`) | 97.2 / 11.2 | 40.3 / 8.8 | 32 / 32 | 0.68 | pass |

The GPU is correct but slower than the CPU on this phone for both prefill and decode (shared DRAM bandwidth, see
[gpu-acceleration.md](gpu-acceleration.md) section 4.1), so the page lets the master choose with the numbers in view
rather than recommending it. A cold first run takes about a minute (kernel compile); later runs reuse the cache.

### In-app self-test on the phone (7 December 2026)

Verified on the SM-A528B with the final build (APK SHA-256 `a6c64b45…`), through the app's own self-test code, Qwen3.5-2B
Q4_K_M, context 2048, 4 threads, 200-token prompt, 32 greedy tokens:

| Device | Prefill t/s | Decode t/s | Greedy agreement | Max first-step logit difference | Verdict |
| --- | --- | --- | --- | --- | --- |
| CPU | 94.7 | 9.03 | — | — | — |
| GPU (Adreno, driver probe OK) | 21.2 | 6.37 | 32 / 32 | 0.95 (limit 2.0) | pass |

- The GPU was offered only after the real test. The setting was restored to CPU afterwards.
- The earlier table above came from the device bench harness, not the app. Its logit difference (0.61) is not comparable
  with this in-app figure (0.95). The in-app numbers are authoritative for the app.
- Not verified on phone in this pass: selecting the GPU and chatting through it, and the CPU fallback after a real GPU
  load error.

## OpenCL patches (applied in glob order with all others by `tools/llama-source.sh`)

- `opencl-split-8bb3cf0.patch`: PR #30185 (per-kernel program split, hand-ported to the pin) plus bug fix 1 (Adreno
  `E031 < 45` GDN qcom-shuffle gate) and bug fix 2 (`CL_KERNEL_WORK_GROUP_SIZE` fallback for the Q6_K GEMV).
- `recurrent-inplace-opencl-8bb3cf0.patch`: in-place recurrent state on OpenCL, subgroup GDN reduction, strided conv
  copy, optional planar Q4_0 (`GGML_OPENCL_Q40_PLANAR=1`, off). It sorts after `recurrent-inplace-8bb3cf0.patch`, which it
  depends on.
- `recurrent-inplace-opencl-driver-8bb3cf0.patch`: exports the OpenCL driver version through the registry
  (`ggml_backend_opencl_driver_version`) so the self-test is keyed by driver.
- CPU numerics: with the OpenCL files excluded, the patched tree differs from the previous one in two lines of
  `ggml-backend.cpp` (scheduler placement of the in-place op) and `delta-net-base.cpp` (host state buffers take the same
  branch as before); both are no-ops for a CPU-only graph. No CPU kernel file changed.

## Limits and open items

- Verified on one device and one driver. Another Adreno or driver must pass its own self-test.
- A driver crash in the middle of generation (not load) ends the app process; only the next start's markers limit the
  damage. The check cannot prove the absence of rare faulty ops.
- Memory: OpenCL copies the weights into device buffers, so a GPU load holds the weights twice until the mapped file
  pages are reclaimed; the load planner does not yet count that.
- Planar Q4_0 (+7 % decode in the research tree) stays off: its batched GEMM halves prefill.
