#pragma once
// The CPU versus GPU check without any JNI (docs/inference-device.md): used by the app and by the device bench.
#include <string>

/** Greedy runs on the CPU and on the GPU, one model in memory at a time; the JSON result is parsed by core NativeSelfTest. Throws on invalid sizes. */
std::string run_gpu_self_test(const std::string &model_path, int threads, int prompt_tokens, int decode_tokens);
