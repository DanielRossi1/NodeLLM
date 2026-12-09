// JNI of parallel requests (docs/continuous-batching.md): configures the parallel context after a load, runs one
// request in a lane on the calling (request) thread and reports the step telemetry. Kotlin side: NativeBatchJni.kt.
#include "engine.hpp"
#include "batch-engine.hpp"
#include "slot-run.hpp"
#include "prompt-tokens.hpp"
#include "prefix-snapshot-engine.hpp"
#include "jni-messages.hpp"
#include "jni-guard.hpp"
#include "llama-log.hpp"
#include <algorithm>
#include <stdexcept>

namespace {
/** The Kotlin TokenSink seen as a SlotSink; every call happens on the request's own thread and JNIEnv. */
class JniSink : public SlotSink {
public:
    JniSink(JNIEnv *env, jobject callback) : env_(env), callback_(callback) {
        auto type = env->GetObjectClass(callback);
        cancelled_ = env->GetMethodID(type, "isCancelled", "()Z");
        chunk_ = env->GetMethodID(type, "onChunk", "([B)V");
        ready_ = env->GetMethodID(type, "onContextReady", "()V");
        env->DeleteLocalRef(type);
        if (!cancelled_ || !chunk_ || !ready_) {
            env->ExceptionClear();
            throw std::runtime_error("Generation callback methods missing");
        }
    }
    bool ready() { env_->CallVoidMethod(callback_, ready_); return !env_->ExceptionCheck(); }
    bool cancelled() override { return env_->CallBooleanMethod(callback_, cancelled_) || env_->ExceptionCheck(); }
    bool emit(const char *data, size_t size) override {
        auto output = env_->NewByteArray(static_cast<jsize>(size));
        if (!output) return false;
        env_->SetByteArrayRegion(output, 0, static_cast<jsize>(size), reinterpret_cast<const jbyte *>(data));
        env_->CallVoidMethod(callback_, chunk_, output);
        env_->DeleteLocalRef(output);
        return !env_->ExceptionCheck();
    }
private:
    JNIEnv *env_; jobject callback_;
    jmethodID cancelled_ = nullptr, chunk_ = nullptr, ready_ = nullptr;
};

void restore_single_context(Engine &engine) {
    engine.batch.reset(); engine.context.reset(); engine.parallel = 1; engine.slot_context = 0;
    // As at load: quantized KV and GPU loads allocate their context eagerly, F16 on the CPU lazily on the first request (bridge.cpp).
    if (eager_context(engine)) engine.context.reset(llama_init_from_model(engine.model.get(), context_params(engine)));
}
}

extern "C" JNIEXPORT void JNICALL
Java_nodellm_android_NativeBatchJni_nativeConfigureParallel(JNIEnv *env, jobject, jlong handle, jint clients, jint slot_context) {
    try {
        if (!handle) throw std::runtime_error("Model missing");
        auto &engine = *reinterpret_cast<Engine *>(handle);
        if (engine.batch) throw std::runtime_error("Parallel requests are already configured");
        if (engine.streamed) throw std::runtime_error("Parallel requests need resident weights");
        if (engine.gpu) throw std::runtime_error("Parallel requests run on the CPU only");
        if (clients < 2 || clients > BatchEngine::kMaximumClients || slot_context < 128) throw std::runtime_error("Invalid parallel lanes");
        engine.mtp.reset(); // mirrors the single-sequence context (engine-mtp.hpp)
        engine.context.reset();
        engine.cache.clear();
        engine.parallel = clients;
        engine.slot_context = std::min(static_cast<int>(slot_context), engine.context_size);
        try {
            engine.context.reset(llama_init_from_model(engine.model.get(), context_params(engine)));
            if (!engine.context) throw std::runtime_error("Not enough memory for the parallel context; lower Parallel requests");
            engine.batch = std::make_shared<BatchEngine>(engine.context.get(), clients, engine.context_size, engine.slot_context);
        } catch (...) { restore_single_context(engine); throw; }
        record_native_log("parallel lanes clients=" + std::to_string(clients) + " slot_context=" + std::to_string(engine.slot_context) +
                          " n_ctx=" + std::to_string(llama_n_ctx(engine.context.get())));
    } JNI_CATCH_VOID(env)
}

extern "C" JNIEXPORT jintArray JNICALL
Java_nodellm_android_NativeBatchJni_nativeGenerateSlot(JNIEnv *env, jobject, jlong handle, jobjectArray roles,
        jobjectArray contents, jobject callback, jobject request_object, jboolean master) {
    try {
        if (!handle || !callback) throw std::runtime_error("Model or callback missing");
        auto [role_values, content_values] = read_messages(env, roles, contents);
        auto &engine = *reinterpret_cast<Engine *>(handle);
        if (!engine.batch) throw std::runtime_error("Parallel requests are not configured");
        auto &batch = *engine.batch;
        auto request = read_generate_request(env, request_object);
        if (!request.images.empty()) throw std::runtime_error("Images are not available with parallel requests");
        prepare_generate_request(request, master ? engine.context_size : batch.slot_context());
        if (request.temperature < 0 || request.temperature > 2 || request.top_p <= 0 || request.top_p > 1)
            throw std::runtime_error("Invalid sampling parameters");
        MeasuredPrompt measured;
        size_t prefix_boundary = 0;
        {
            std::lock_guard<std::mutex> lock(batch.prompt_mutex);
            measured = measure_prompt(engine, role_values, content_values, request.tools, request.thinking);
            if (!request.sampling.cache_owner.empty() || !master) // a lane request with a system message: pin or adopt its prefix
                prefix_boundary = system_prefix_tokens(engine, role_values, content_values, request.tools, request.thinking, measured.tokens);
        }
        JniSink sink(env, callback);
        GenerationStats stats{static_cast<int>(measured.tokens.size()), 0, 2};
        stats.prompt_fallback = measured.fallback ? 1 : 0;
        // Warm-ups save prefix snapshots of the single-sequence path; parallel lanes keep no snapshots.
        if (!sink.ready() || request.prefill_only) { stats.reason = request.prefill_only ? 0 : 2; }
        else {
            const auto *vocab = llama_model_get_vocab(engine.model.get());
            SlotRequest slot{std::move(measured.tokens), std::move(measured.text), request.maximum_tokens,
                             request.sampling.reasoning_budget, request.sampling.cache_owner, master == JNI_TRUE, prefix_boundary};
            const auto result = run_slot(batch, vocab, slot, [&](bool prefilled) {
                auto options = request.sampling;
                options.prefilled_reasoning = prefilled;
                return make_sampler(vocab, request.temperature, request.top_p, options);
            }, sink);
            stats.completion_tokens = result.completion_tokens; stats.reason = result.reason; stats.reused_tokens = result.reused_tokens;
            stats.prefill_ms = result.prefill_ms; stats.decode_ms = result.decode_ms; stats.reasoning_tokens = result.reasoning_tokens;
        }
        if (env->ExceptionCheck()) return nullptr;
        const jint values[] = {stats.prompt_tokens, stats.completion_tokens, stats.reason, stats.reused_tokens,
            stats.prompt_fallback, stats.prefill_ms, stats.decode_ms, stats.reasoning_tokens, 0, 0, 0, 0, 0};
        static_assert(sizeof(values) / sizeof(values[0]) == kGenerationStatsFields);
        auto result = env->NewIntArray(kGenerationStatsFields);
        if (result) env->SetIntArrayRegion(result, 0, kGenerationStatsFields, values);
        return result;
    } JNI_CATCH(env, nullptr)
}

/** [clients, slot context, busy lanes, live slots, steps, tokens, sampled tokens, max sampled per step, sampled t/s x1000]; null when off. */
extern "C" JNIEXPORT jlongArray JNICALL
Java_nodellm_android_NativeBatchJni_nativeParallelStats(JNIEnv *env, jobject, jlong handle) {
    try {
        if (!handle) return nullptr;
        const auto &engine = *reinterpret_cast<Engine *>(handle);
        if (!engine.batch) return nullptr;
        auto &batch = *engine.batch;
        const auto telemetry = batch.group().telemetry();
        const jlong values[] = {batch.clients(), batch.slot_context(), batch.active(), telemetry.members,
            static_cast<jlong>(telemetry.steps), static_cast<jlong>(telemetry.tokens), static_cast<jlong>(telemetry.outputs),
            telemetry.max_outputs, static_cast<jlong>(telemetry.outputs_per_second * 1000.0)};
        auto result = env->NewLongArray(9);
        if (result) env->SetLongArrayRegion(result, 0, 9, values);
        return result;
    } JNI_CATCH(env, nullptr)
}
