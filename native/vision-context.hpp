#pragma once
// The projector attached to a loaded language model: owns the mtmd context. Declared in Engine after the llama context, so it
// is freed first and always before the model. Encode and decode through it are not thread-safe: only the single inference slot
// (the engine lock held by the caller) may use it.
#include "abort-signal.hpp"
#include <cstdint>

struct mtmd_context;

/** Cancellation poll of the image encoder (ggml eval callback of the projector graph); see vision-projector.cpp. */
struct EncodeWatch {
    AbortSignal *abort = nullptr;
    unsigned nodes = 0;
};

struct VisionContext {
    mtmd_context *context = nullptr;
    int max_image_tokens = 0;     // explicit cap, checked after tokenization and before any encode
    bool mrope = false;           // positions follow n_pos (M-RoPE): the cursor never equals the token count
    EncodeWatch watch;            // read by the encoder callback for the lifetime of [context]
    VisionContext() = default;
    VisionContext(const VisionContext &) = delete;
    VisionContext &operator=(const VisionContext &) = delete;
    ~VisionContext();
};
