#pragma once
#include <jni.h>
#include "generate-request.hpp"
#include "sampling.hpp"
#include "prompt-template.hpp"
#include "prompt-cache.hpp"
#include "prompt-segments.hpp"
#include "prefix-snapshot-engine.hpp"
#include "step-checkpoint.hpp"
#include "step-checkpoint-engine.hpp"
#include "gpu-load-policy.hpp"
#include "kv-cache-types.hpp"
#include "kv-growth-guard.hpp"
#include "load-mode.hpp"
#include "stream-weights.hpp"
#include "mtp-draft.hpp"
#include "user-history.hpp"
#include "engine-runtime.hpp"
#include "vision-context.hpp"
#include <llama.h>
#include <memory>
#include <string>
#include <vector>

class BatchEngine; // parallel lanes (batch-engine.hpp); shared_ptr so this header needs no complete type

struct Engine {
    // Declared first, so it is destroyed last: the model and context read its slots and callback (streaming only).
    std::unique_ptr<StreamedWeights> streamed;
    // Declared before the model and the context: they hold pointers into it (compute pool, abort flag).
    EngineRuntime runtime;
    std::unique_ptr<llama_model, decltype(&llama_model_free)> model{nullptr, llama_model_free};
    // Declared after model: the context is freed before its model.
    std::unique_ptr<llama_context, decltype(&llama_free)> context{nullptr, llama_free};
    // Declared after context: the projector (mtmd) is freed before the context and the model; failure to attach leaves this null.
    std::unique_ptr<VisionContext> vision;
    // Declared after context: the MTP draft context mirrors `context` and is freed before it (engine-mtp.hpp).
    std::unique_ptr<MtpDraft> mtp;
    bool mtp_head = false; // the model was loaded with its MTP block (bridge.cpp, gguf_has_mtp_head)
    std::unique_ptr<PromptTemplate> prompt_template;
    int context_size;
    int threads;        // decode (generation) threads
    int threads_batch;  // prompt processing threads; planned separately from decode
    KvChoice kv;                    // K/V cache types and flash attention, decided at load (kv-cache-types.hpp, engine-memory.cpp)
    bool flash_memory_guard = false; // opt-in: fused attention when the unfused scores would exceed 128 MiB
    int batch_size = 256;        // n_batch, logical prompt batch (validated by BatchPlanning in core)
    int micro_batch_size = 256;  // n_ubatch, physical batch; never larger than batch_size
    /** Weights come from storage in streamed mode (native/stream-weights.hpp); the file is mapped without lock or prefetch. */
    bool streaming = false;
    bool gpu = false;      // layers run on the OpenCL device (gpu-backend.hpp); speculation and parallel lanes are off
    LoadMode load_mode = LoadMode::Resident; // how the weights of this load are kept (native/load-mode.hpp)
    uint64_t streaming_budget = 0;           // RAM the streamed plan was allowed, in bytes (streaming only)
    std::string template_source;
    UserHistories histories;        // per-owner drafting corpora, dropped with the model (user-history.hpp)
    PromptCache<llama_token> cache; // what the reused context holds, see prompt-cache.hpp
    PrefixCache prefix;             // stable system-prefix copies, see prefix-snapshot-engine.hpp
    StepCheckpoint step;            // state after the latest step's prompt, exact-state models only (step-checkpoint.hpp)
    StepCheckpoint turn;            // state before the latest turn's tail: what the next turn of the chat shares (step-checkpoint.hpp)
    PromptControls controls; // vocabulary markers, see prompt-controls.hpp
    bool controls_ready = false;
    int parallel = 1;     // client lanes of the parallel context; 1 = single sequence (docs/continuous-batching.md)
    int slot_context = 0; // prompt + output limit of a client lane when parallel > 1
    // Declared last, destroyed first: the lanes use `context`. Set only by nativeConfigureParallel (slot-jni.cpp).
    std::shared_ptr<BatchEngine> batch;
};

inline void fail(JNIEnv *env, const std::string &message) {
    if (!env->ExceptionCheck())
        env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), message.c_str());
}

inline std::string bytes(JNIEnv *env, jbyteArray input) {
    const auto length = env->GetArrayLength(input);
    std::string value(length, '\0');
    env->GetByteArrayRegion(input, 0, length, reinterpret_cast<jbyte *>(value.data()));
    return value;
}

inline jintArray to_int_array(JNIEnv *env, const std::vector<int32_t> &values) {
    auto result = env->NewIntArray(static_cast<jsize>(values.size()));
    if (result && !values.empty()) env->SetIntArrayRegion(result, 0, static_cast<jsize>(values.size()), values.data());
    return result;
}

// prompt_fallback: 1 when the prompt used the marker-neutralizing fallback (see PromptTemplate::render_pieces).
// prefill_ms: time to decode the prompt tokens that were not reused; decode_ms: sampling and decoding of the answer;
// reasoning_tokens: sampled tokens emitted while inside <think> (diagnostic, an estimate of the reasoning share).
struct GenerationStats {
    int prompt_tokens; int completion_tokens; int reason; int reused_tokens = 0; int prompt_fallback = 0;
    int prefill_ms = 0; int decode_ms = 0; int reasoning_tokens = 0;
    int major_faults = 0; // storage page-fault waits of this turn, prefix restore included (whole process; zero when unreadable)
    int prefix_source = 0; // PrefixSource: 0 decoded, 1 restored from RAM, 2 restored from disk
    int prefill_major_faults = 0; // part of major_faults after the prefix plan, up to the end of prompt decode
    int prefix_boundary = 0;      // tokens of the stable prefix planned for this request (0 when it has no owner or no prefix)
    int decode_major_faults = 0;  // part of major_faults while sampling the answer
};
/** Number of ints in the JNI result of nativeGenerate; keep in step with NativeBackend.kt. */
constexpr int kGenerationStatsFields = 13;
llama_context_params context_params(const Engine &engine);
/** Bytes one more token adds to the KV cache of [context] (0 when it holds no cells); input of KvGrowthGuard. */
inline uint64_t kv_bytes_per_token(llama_context *context) { return llama_memory_bytes_per_token(llama_get_memory(context)); }
/** Fixes engine.kv for the loaded model: K/V types as requested, flash attention by flash-attention-policy.hpp. */
void choose_kv(Engine &engine, int cache_k, int cache_v);
/** True when the load creates the context now: quantized or asymmetric KV and GPU loads; the F16/F16 CPU context is lazy (bridge.cpp). */
inline bool eager_context(const Engine &engine) { return !engine.kv.symmetric_f16() || engine.gpu; }
/** Streamed automatic batches: sets engine batch sizes once at load; returns the log line, empty when unchanged. */
std::string resolve_streamed_batches(Engine &engine);
/** Reads the Kotlin NativeGenerateRequest object (native/generate-request-jni.cpp). */
GenerateRequest read_generate_request(JNIEnv *env, jobject object);

GenerationStats generate(JNIEnv *env, Engine &engine, const std::vector<std::string> &roles,
              const std::vector<std::string> &contents, const GenerateRequest &request, jobject callback,
              std::vector<float> *prompt_logits = nullptr);
/** The body of generate (generation.cpp): `stats` is filled as it advances, so generate() can report a mid-graph cancel. */
GenerationStats generate_request(JNIEnv *env, Engine &engine, const std::vector<std::string> &roles,
              const std::vector<std::string> &contents, const GenerateRequest &request, jobject callback,
              std::vector<float> *prompt_logits, GenerationStats &stats);
