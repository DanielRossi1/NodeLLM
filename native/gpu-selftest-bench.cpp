// Device bench for the GPU self-test without the app: gpu-selftest-bench <backend-dir> <model.gguf> [threads] [prompt] [decode].
// Always pass a model small enough for the phone's free RAM (the check loads it once on the CPU, then once on the GPU).
#include "gpu-selftest.hpp"
#include "ggml-backend.h"
#include "llama.h"
#include <cstdio>
#include <cstdlib>

int main(int argc, char **argv) {
    if (argc < 3) { std::fprintf(stderr, "usage: %s <backend-dir> <model.gguf> [threads] [prompt] [decode]\n", argv[0]); return 2; }
    llama_backend_init();
    ggml_backend_load_all_from_path(argv[1]);
    try {
        std::puts(run_gpu_self_test(argv[2], argc > 3 ? std::atoi(argv[3]) : 4, argc > 4 ? std::atoi(argv[4]) : 200, argc > 5 ? std::atoi(argv[5]) : 32).c_str());
    } catch (const std::exception &error) { std::fprintf(stderr, "self-test error: %s\n", error.what()); return 1; }
    return 0;
}
