#include "engine.hpp"
#include "llama-ext.h"
#include "ggml-backend.h"
#include "streaming-setup.hpp"
#include "kv-cache-types.hpp"
#include "stream-ubatch.hpp"
#include <stdexcept>
#include <string>
#include <vector>
#include "jni-guard.hpp"

/** Flash attention as context_params requests it: only the quantized KV formats force it on (AUTO elsewhere is not assumed). */
bool flash_attention_enabled(const Engine &engine) {
    return engine.cache_type != GGML_TYPE_F16 && kv_cache_type_quantized(engine.cache_type);
}

// Isolates the version-pinned staging memory API from the rest of the adapter.
llama_context_params context_params(const Engine &engine) {
    auto params = llama_context_default_params();
    // Sizes come from the preset (core BatchPlanning): automatic is 512 when streaming, 256 otherwise.
    params.n_ctx = engine.context_size; params.n_batch = engine.batch_size; params.n_ubatch = engine.micro_batch_size;
    params.swa_full = false;
    params.n_threads = engine.threads; params.n_threads_batch = engine.threads_batch;
    if (engine.cache_type != GGML_TYPE_F16) {
        params.type_k = params.type_v = static_cast<ggml_type>(engine.cache_type);
        // Quantized V requires FA; never silently fall back. Unquantized formats keep the default.
        if (flash_attention_enabled(engine)) params.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_ENABLED;
    }
    if (engine.streamed && engine.streamed->streams_blocks()) { // block streaming only; resident and expert-mapped contexts keep cb_eval null
        params.cb_eval = streaming_eval_callback;
        params.cb_eval_user_data = engine.streamed.get();
    }
    return params;
}

extern "C" JNIEXPORT jlongArray JNICALL
Java_nodellm_android_NativeBackend_nativeMemory(JNIEnv *env, jobject, jlong handle) {
    try {
        if (!handle) throw std::runtime_error("Model missing");
        const auto &engine = *reinterpret_cast<Engine *>(handle);
        jlong values[] = {static_cast<jlong>(llama_model_size(engine.model.get())), -1, -1, -1, engine.context_size, 0};
        if (engine.context) {
            values[1] = values[2] = values[3] = 0;
            for (const auto &[type, memory] : llama_get_memory_breakdown(engine.context.get())) {
                (void) type;
                values[1] += memory.model; values[2] += memory.context; values[3] += memory.compute;
            }
            values[4] = llama_n_ctx(engine.context.get()); values[5] = 1;
        }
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
        for (const auto &[buffer_type, memory] : llama_get_memory_breakdown(engine.context.get())) {
            rows.push_back(std::string(ggml_backend_buft_name(buffer_type)) + "\t" + std::to_string(memory.model) + "\t" +
                           std::to_string(memory.context) + "\t" + std::to_string(memory.compute));
        }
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
