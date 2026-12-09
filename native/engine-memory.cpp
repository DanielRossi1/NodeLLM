#include "engine.hpp"
#include "llama-ext.h"
#include "ggml-backend.h"
#include "streaming-setup.hpp"
#include "kv-cache-types.hpp"
#include "flash-attention-policy.hpp"
#include "stream-ubatch.hpp"
#include "ngram-draft.hpp"
#include "batch-engine.hpp"
#include <stdexcept>
#include <string>
#include <vector>
#include "jni-guard.hpp"
#include "llama-log.hpp"

/** Flash attention as context_params requests it (flash-attention-policy.hpp): on for quantized KV only. */
bool flash_attention_enabled(const Engine &engine) { return engine.kv.flash; }

void choose_kv(Engine &engine, int cache_k, int cache_v) {
    const auto model = engine.model.get();
    // The context pads n_ctx to 256 (llama-context.cpp); the scores size uses the context the load will allocate.
    const auto decision = decide_flash_attention(cache_v, model ? static_cast<uint32_t>(llama_model_n_head(model)) : 0,
        static_cast<uint32_t>(engine.micro_batch_size), static_cast<uint32_t>(engine.context_size), engine.flash_memory_guard);
    engine.kv = {cache_k, cache_v, decision.type == LLAMA_FLASH_ATTN_TYPE_ENABLED, decision.reason};
    // Untouched KV pages cost no RAM (patch zz-p2-kv-lazy, identical logits); the GPU keeps its own buffers.
    llama_kv_lazy_zero_set(!engine.gpu);
    record_native_log(std::string("KV cache K=") + ggml_type_name(static_cast<ggml_type>(cache_k)) + " V=" + ggml_type_name(static_cast<ggml_type>(cache_v)) +
                      " flash=" + (engine.kv.flash ? "on (" : "off (") + engine.kv.reason + ") lazy=" + (engine.gpu ? "off" : "on"));
}

// Isolates the version-pinned staging memory API from the rest of the adapter.
llama_context_params context_params(const Engine &engine) {
    auto params = llama_context_default_params();
    // Sizes come from the preset (core BatchPlanning): automatic is 512 when streaming, 256 otherwise.
    params.n_ctx = engine.context_size; params.n_batch = engine.batch_size; params.n_ubatch = engine.micro_batch_size;
    params.swa_full = false;
    // Decodes read the last token's logits, speculative verification reads at most draft + 1 rows. Without a cap the
    // compute buffer reserves n_ubatch x n_vocab floats (about 250 MB at 256 x 248k vocab) that a prompt never touches.
    params.n_outputs_max = static_cast<uint32_t>(NgramDraftConfig{}.max_draft + 1);
    // Per-token recurrent snapshots let a rejected draft roll back without re-decoding (hybrid models, e.g. Qwen3.5).
    params.n_rs_seq = recurrent_snapshots(engine.gpu, NgramDraftConfig{}.max_draft); // snapshots serve rejected drafts; none on the GPU
    params.n_threads = engine.threads; params.n_threads_batch = engine.threads_batch;
    params.type_k = static_cast<ggml_type>(engine.kv.type_k);
    params.type_v = static_cast<ggml_type>(engine.kv.type_v);
    // Explicit, never AUTO (which turns FA on for F16 too, slower on CPU): decided once by choose_kv.
    params.flash_attn_type = engine.kv.flash ? LLAMA_FLASH_ATTN_TYPE_ENABLED : LLAMA_FLASH_ATTN_TYPE_DISABLED;
    if (engine.streamed && engine.streamed->streams_blocks()) { // block streaming: block markers
        params.cb_eval = streaming_eval_callback;
        params.cb_eval_user_data = engine.streamed.get();
    }
    if (engine.parallel > 1) apply_parallel_params(params, engine.parallel, engine.context_size, engine.slot_context);
    return params;
}

extern "C" JNIEXPORT jlongArray JNICALL
Java_nodellm_android_NativeBackend_nativeMemory(JNIEnv *env, jobject, jlong handle) {
    try {
        if (!handle) throw std::runtime_error("Model missing");
        const auto &engine = *reinterpret_cast<Engine *>(handle);
        jlong values[] = {static_cast<jlong>(llama_model_size(engine.model.get())), -1, -1, -1, engine.context_size, 0};
        auto read = [&] {
            values[1] = values[2] = values[3] = 0;
            for (const auto &[type, memory] : llama_get_memory_breakdown(engine.context.get())) {
                (void) type;
                values[1] += memory.model; values[2] += memory.context; values[3] += memory.compute;
            }
            values[4] = llama_n_ctx(engine.context.get()); values[5] = 1;
        };
        // Parallel lanes decode on other threads: the buffers are read between two steps (batch-group.hpp).
        if (engine.context) { if (engine.batch) engine.batch->group().exclusive(read); else read(); }
        auto result = env->NewLongArray(6);
        if (result) env->SetLongArrayRegion(result, 0, 6, values);
        return result;
    } JNI_CATCH(env, nullptr)
}

/** One row per llama buffer type: "name<TAB>model<TAB>context<TAB>compute" (bytes). Empty without a context. */
extern "C" JNIEXPORT jobjectArray JNICALL
Java_nodellm_android_NativeBackend_nativeBuffers(JNIEnv *env, jobject, jlong handle) {
    try {
        if (!handle || !reinterpret_cast<Engine *>(handle)->context) return nullptr;
        const auto &engine = *reinterpret_cast<Engine *>(handle);
        std::vector<std::string> rows;
        auto read = [&] {
            for (const auto &[buffer_type, memory] : llama_get_memory_breakdown(engine.context.get()))
                rows.push_back(std::string(ggml_backend_buft_name(buffer_type)) + "\t" + std::to_string(memory.model) + "\t" +
                               std::to_string(memory.context) + "\t" + std::to_string(memory.compute));
        };
        if (engine.batch) engine.batch->group().exclusive(read); else read();
        auto string_class = env->FindClass("java/lang/String");
        auto result = env->NewObjectArray(static_cast<jsize>(rows.size()), string_class, nullptr);
        for (jsize index = 0; result && index < static_cast<jsize>(rows.size()); ++index)
            env->SetObjectArrayElement(result, index, env->NewStringUTF(rows[index].c_str()));
        return result;
    } JNI_CATCH(env, nullptr)
}

std::string resolve_streamed_batches(Engine &engine) {
    const auto automatic = static_cast<int>(kAutomaticStreamingBatch);
    if (!engine.streamed || !engine.streamed->streams_blocks() || !engine.model) return {};
    if (engine.batch_size != automatic || engine.micro_batch_size != automatic) return {};
    const uint32_t ubatch = choose_streamed_ubatch(static_cast<uint32_t>(llama_model_n_embd(engine.model.get())),
        static_cast<uint32_t>(llama_model_n_head(engine.model.get())), static_cast<uint32_t>(engine.context_size),
        flash_attention_enabled(engine), kStreamedActivationAllowanceBytes, kAutomaticStreamingBatch);
    engine.batch_size = engine.micro_batch_size = static_cast<int>(ubatch);
    return "streamed batch n_batch=" + std::to_string(ubatch) + " n_ubatch=" + std::to_string(ubatch) +
           " context=" + std::to_string(engine.context_size) + " flash=" + (flash_attention_enabled(engine) ? "1" : "0");
}

/** Batch sizes the loaded context uses: the created context's values, or the planned ones before it exists (F16 is lazy). */
extern "C" JNIEXPORT jlongArray JNICALL
Java_nodellm_android_NativeBackend_nativeBatchSizes(JNIEnv *env, jobject, jlong handle) {
    try {
        if (!handle) throw std::runtime_error("Model missing");
        const auto &engine = *reinterpret_cast<Engine *>(handle);
        jlong values[] = {engine.batch_size, engine.micro_batch_size};
        if (engine.context) {
            values[0] = static_cast<jlong>(llama_n_batch(engine.context.get()));
            values[1] = static_cast<jlong>(llama_n_ubatch(engine.context.get()));
        }
        auto result = env->NewLongArray(2);
        if (result) env->SetLongArrayRegion(result, 0, 2, values);
        return result;
    } JNI_CATCH(env, nullptr)
}
