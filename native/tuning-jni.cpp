#include "engine.hpp"
#include "kv-clear.hpp"
#include <atomic>
#include <chrono>
#include <stdexcept>
#include "jni-guard.hpp"

// Set by the Kotlin side while queued work waits. A measurement checks it between tokens and returns without a result,
// so a request never waits for a whole benchmark run. Only this flag crosses threads; the context stays under the backend lock.
static std::atomic<bool> g_bench_yield{false};

// llama_perf_context reports zero milliseconds for this pinned build, so the timed phases are measured here.
using BenchClock = std::chrono::steady_clock;
static double elapsed_ms(BenchClock::time_point since) {
    return std::chrono::duration<double, std::milli>(BenchClock::now() - since).count();
}

// Synthetic token ids for timing only: no user data enters the benchmark.
static llama_token synthetic_token(size_t index, int vocab_size) {
    return static_cast<llama_token>((index * 7919 + 13) % static_cast<size_t>(vocab_size));
}

// Timing runs bypass decode_metered (it would mirror synthetic tokens into a bound draft head) but keep the streaming
// guarantee: a block-streaming decode counts only when it ran one complete, ordered sweep.
static int verified_decode(Engine &engine, llama_context *context, llama_batch batch) {
    StreamedWeights *weights = engine.streamed.get();
    const uint64_t passes = weights ? weights->begin_decode() : 0;
    const int status = weights ? weights->verify_decode(passes, llama_decode(context, batch)) : llama_decode(context, batch);
    if (status != 0) clear_kv(context, true); // the failed run may leave partial writes; the next clear must zero them
    return status;
}

extern "C" JNIEXPORT void JNICALL
Java_nodellm_android_NativeTuningJni_nativeSetThreads(JNIEnv *env, jobject, jlong handle, jint decode, jint batch) {
    try {
        if (!handle) throw std::runtime_error("Model missing");
        if (decode < 1 || decode > 32 || batch < 1 || batch > 32) throw std::runtime_error("Invalid thread count");
        auto &engine = *reinterpret_cast<Engine *>(handle);
        engine.threads = decode;
        engine.threads_batch = batch;
        // Live context: the new counts apply without reloading weights; fresh contexts read them in context_params.
        if (engine.context) llama_set_n_threads(engine.context.get(), decode, batch);
    } JNI_CATCH_VOID(env)
}

extern "C" JNIEXPORT void JNICALL
Java_nodellm_android_NativeTuningJni_nativeRequestBenchYield(JNIEnv *, jobject, jboolean requested) {
    g_bench_yield.store(requested == JNI_TRUE, std::memory_order_relaxed);
}

extern "C" JNIEXPORT jdoubleArray JNICALL
Java_nodellm_android_NativeTuningJni_nativeBench(JNIEnv *env, jobject, jlong handle, jint prompt_tokens, jint decode_tokens) {
    try {
        if (!handle) throw std::runtime_error("Model missing");
        if (prompt_tokens < 2 || decode_tokens < 1) throw std::runtime_error("Invalid benchmark length");
        auto &engine = *reinterpret_cast<Engine *>(handle);
        if (prompt_tokens + decode_tokens > engine.context_size) throw std::runtime_error("Benchmark exceeds context");
        if (!engine.context) engine.context.reset(llama_init_from_model(engine.model.get(), context_params(engine)));
        if (!engine.context) throw std::runtime_error("Unable to allocate inference context");
        auto *context = engine.context.get();
        const auto *vocab = llama_model_get_vocab(engine.model.get());
        const int vocab_size = llama_vocab_n_tokens(vocab);
        // The timed run replaces the KV cache, so the reusable prompt prefix is dropped and rebuilt by the next request.
        clear_kv(context);
        engine.cache.clear();
        std::vector<llama_token> prompt(prompt_tokens);
        for (int i = 0; i < prompt_tokens; ++i) prompt[i] = synthetic_token(i, vocab_size);
        const auto prefill_start = BenchClock::now();
        bool yielded = false;
        for (int offset = 0; offset < prompt_tokens && !yielded; offset += engine.batch_size) {
            yielded = g_bench_yield.load(std::memory_order_relaxed);
            if (yielded) break;
            const int count = std::min(engine.batch_size, prompt_tokens - offset);
            if (verified_decode(engine, context, llama_batch_get_one(prompt.data() + offset, count))) throw std::runtime_error("Benchmark prefill failed");
        }
        const double prefill_ms = elapsed_ms(prefill_start);
        const auto decode_start = BenchClock::now();
        for (int i = 0; i < decode_tokens && !yielded; ++i) {
            yielded = g_bench_yield.load(std::memory_order_relaxed);
            if (yielded) break;
            const auto token = synthetic_token(prompt_tokens + i, vocab_size);
            if (verified_decode(engine, context, llama_batch_get_one(const_cast<llama_token *>(&token), 1))) throw std::runtime_error("Benchmark decode failed");
        }
        const double decode_ms = elapsed_ms(decode_start);
        clear_kv(context);
        engine.cache.clear();
        // An interrupted run has no timings; null tells the Kotlin side to stop the sweep.
        if (yielded) return nullptr;
        const jdouble values[] = {prefill_ms, static_cast<jdouble>(prompt_tokens), decode_ms, static_cast<jdouble>(decode_tokens)};
        auto result = env->NewDoubleArray(4);
        if (result) env->SetDoubleArrayRegion(result, 0, 4, values);
        return result;
    } JNI_CATCH(env, nullptr)
}

// Verification-cost probe for the speculative selector: per repetition, a fixed synthetic prefix is decoded, then one batch
// of `rows` tokens with logits on every row (the shape of a speculative verify) is timed. Returns one time per repetition.
extern "C" JNIEXPORT jdoubleArray JNICALL
Java_nodellm_android_NativeTuningJni_nativeVerifyBench(JNIEnv *env, jobject, jlong handle, jint rows, jint reps) {
    try {
        if (!handle) throw std::runtime_error("Model missing");
        constexpr int kPrefix = 32;
        if (rows < 1 || rows > 16 || reps < 1 || reps > 32) throw std::runtime_error("Invalid verify benchmark");
        auto &engine = *reinterpret_cast<Engine *>(handle);
        if (kPrefix + rows > engine.context_size) throw std::runtime_error("Benchmark exceeds context");
        if (!engine.context) engine.context.reset(llama_init_from_model(engine.model.get(), context_params(engine)));
        if (!engine.context) throw std::runtime_error("Unable to allocate inference context");
        auto *context = engine.context.get();
        const int vocab_size = llama_vocab_n_tokens(llama_model_get_vocab(engine.model.get()));
        std::vector<jdouble> times;
        for (int r = 0; r < reps && !g_bench_yield.load(std::memory_order_relaxed); ++r) {
            clear_kv(context);
            engine.cache.clear();
            std::vector<llama_token> prefix(kPrefix);
            for (int i = 0; i < kPrefix; ++i) prefix[i] = synthetic_token(i, vocab_size);
            if (verified_decode(engine, context, llama_batch_get_one(prefix.data(), kPrefix))) throw std::runtime_error("Verify benchmark prefix failed");
            llama_batch batch = llama_batch_init(rows, 0, 1);
            for (int i = 0; i < rows; ++i) {
                batch.token[i] = synthetic_token(static_cast<size_t>(kPrefix + i), vocab_size);
                batch.pos[i] = kPrefix + i; batch.n_seq_id[i] = 1; batch.seq_id[i][0] = 0; batch.logits[i] = 1;
            }
            batch.n_tokens = rows;
            const auto start = BenchClock::now();
            const int status = verified_decode(engine, context, batch);
            times.push_back(elapsed_ms(start));
            llama_batch_free(batch);
            if (status) throw std::runtime_error("Verify benchmark batch failed");
        }
        clear_kv(context);
        engine.cache.clear();
        if (times.empty()) return nullptr;  // yielded before the first repetition
        auto result = env->NewDoubleArray(static_cast<jsize>(times.size()));
        if (result) env->SetDoubleArrayRegion(result, 0, static_cast<jsize>(times.size()), times.data());
        return result;
    } JNI_CATCH(env, nullptr)
}
