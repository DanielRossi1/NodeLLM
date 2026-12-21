#include "engine.hpp"
#include "jni-guard.hpp"
#include "thermal-band.hpp"
#if defined(__ANDROID__)
#include <malloc.h>
#endif

// Thin JNI for the Kotlin runtime signals (android/.../NativeRuntimeJni.kt). Policy lives in Kotlin (core/ThermalBand.kt,
// core/TrimPolicy.kt); this file only forwards to whatever the engine already offers.

/** The thermal band chosen by the Kotlin governor; the decode loop reads it through current_thermal_band() (thermal-band.hpp). */
extern "C" JNIEXPORT void JNICALL
Java_nodellm_android_NativeRuntimeJni_nativeSetThermalBand(JNIEnv *, jobject, jint band) {
    publish_thermal_band(band);
}

namespace {
// Returns freed malloc arenas to the kernel (bionic M_PURGE); a no-op where the allocator lacks it (host builds).
void purge_allocator() {
#if defined(__ANDROID__) && defined(M_PURGE)
    mallopt(M_PURGE, 0);
#endif
}

constexpr int kSoft = 1;
constexpr int kHard = 2;
}  // namespace

/**
 * Gives memory back. SOFT drops what is rebuilt on demand (prefix RAM tier, drafting histories) and purges malloc arenas.
 * HARD also frees the inference context and its MTP mirror: the next request recreates them (generation.cpp, engine-mtp.hpp),
 * so the KV cache and the prompt-cache mirror are cleared together. Parallel lanes decode without the Kotlin backend lock,
 * so with lanes active only the allocator is purged. Called by Kotlin under the backend monitor, never during a single-sequence request.
 * TODO(p-ram): call llama_memory_trim(memory, true) for SOFT once the lazy-KV patch provides it (releases the unused KV tail).
 * Returns true when the level was applied (false for an unknown level).
 */
extern "C" JNIEXPORT jboolean JNICALL
Java_nodellm_android_NativeRuntimeJni_nativeTrim(JNIEnv *env, jobject, jlong handle, jint level) {
    try {
        if (!handle) throw std::runtime_error("Model missing");
        if (level != kSoft && level != kHard) return JNI_FALSE;
        auto &engine = *reinterpret_cast<Engine *>(handle);
        if (!engine.batch) {
            engine.prefix.memory.clear();
            engine.turn.clear(); // the lower-value copy goes at the first sign of memory pressure
            engine.histories.clear();
            if (level == kHard) {
                engine.step.clear();
                engine.mtp.reset();
                engine.context.reset();
                engine.cache.clear();
            }
        }
        purge_allocator();
        return JNI_TRUE;
    } JNI_CATCH(env, JNI_FALSE)
}

/**
 * Kernel thread ids of the native compute workers, for the ADPF hint session: the persistent pool's threads once a
 * request has started them (ComputePool::tids, 0 = not started yet and dropped here). Empty before the first request,
 * without a pool (GPU, parallel lanes) or when the CPU backend lacks the pool entry points; Kotlin then reports for
 * the calling decode thread alone. The engine owns the pool, so call it under the backend lock like nativeTrim.
 */
extern "C" JNIEXPORT jintArray JNICALL
Java_nodellm_android_NativeRuntimeJni_nativeWorkerTids(JNIEnv *env, jobject, jlong handle) {
    try {
        if (!handle) throw std::runtime_error("Model missing");
        std::vector<int32_t> tids;
        if (const auto &pool = reinterpret_cast<Engine *>(handle)->runtime.pool)
            for (const int32_t tid : pool->tids()) if (tid > 0) tids.push_back(tid);
        return to_int_array(env, tids);
    } JNI_CATCH(env, nullptr)
}

/**
 * Stops the running generation of this engine at the next graph node (abort-signal.hpp), without waiting for the 25 ms
 * poll of the Java callback's isCancelled. Safe from any thread and without the backend lock; a no-op when no request
 * is armed. The request still ends through its normal cancelled path (reason 2).
 */
extern "C" JNIEXPORT void JNICALL
Java_nodellm_android_NativeRuntimeJni_nativeRequestAbort(JNIEnv *env, jobject, jlong handle) {
    try {
        if (!handle) throw std::runtime_error("Model missing");
        reinterpret_cast<Engine *>(handle)->runtime.abort.request();
    } JNI_CATCH_VOID(env)
}
