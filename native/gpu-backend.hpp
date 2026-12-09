#pragma once
// The OpenCL GPU backend (docs/inference-device.md): a loadable ggml module opened only when the master's device choice or
// the self-test needs it. CPU loads never see the GPU device, because they pass an explicit empty device list.
#include "ggml-backend.h"

/** The first GPU device of the registry, or null when the OpenCL module is not loaded or found no device. */
inline ggml_backend_dev_t find_gpu_device() {
    for (size_t index = 0; index < ggml_backend_dev_count(); ++index) {
        auto *device = ggml_backend_dev_get(index);
        if (ggml_backend_dev_type(device) == GGML_BACKEND_DEVICE_TYPE_GPU) return device;
    }
    return nullptr;
}

/** Model devices for llama: the GPU alone, or an empty list (CPU only). The array is null-terminated and static. */
inline ggml_backend_dev_t *model_devices(bool gpu) {
    static ggml_backend_dev_t cpu_only[1] = {nullptr};
    static ggml_backend_dev_t gpu_only[2] = {nullptr, nullptr};
    if (!gpu) return cpu_only;
    gpu_only[0] = find_gpu_device();
    return gpu_only;
}
