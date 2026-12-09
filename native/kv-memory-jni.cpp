#include "engine.hpp"
#include "batch-engine.hpp"
#include "jni-guard.hpp"
#include <stdexcept>

// KV cache residency of the loaded context (patch zz-p2-kv-lazy): the buffers are lazily zero-filled anonymous mappings, so the
// resident share follows the written cells. Parallel lanes decode on other threads: the buffers are touched between two steps.
namespace {
template <typename Read>
jlong read_kv(jlong handle, Read read) {
    if (!handle) throw std::runtime_error("Model missing");
    auto &engine = *reinterpret_cast<Engine *>(handle);
    if (!engine.context) return 0;
    size_t value = 0;
    auto run = [&] { value = read(llama_get_memory(engine.context.get())); };
    if (engine.batch) engine.batch->group().exclusive(run); else run();
    return static_cast<jlong>(value);
}
} // namespace

/** Bytes of the KV cache currently backed by physical pages (the whole buffer when the cache is not lazy); 0 without a context. */
extern "C" JNIEXPORT jlong JNICALL
Java_nodellm_android_NativeBackend_nativeKvResident(JNIEnv *env, jobject, jlong handle) {
    try { return read_kv(handle, [](llama_memory_t memory) { return llama_memory_resident_bytes(memory); }); } JNI_CATCH(env, 0)
}

/** Gives the pages of unused KV cells back to the OS; returns the bytes released. Same locking as a generation step. */
extern "C" JNIEXPORT jlong JNICALL
Java_nodellm_android_NativeBackend_nativeTrimKv(JNIEnv *env, jobject, jlong handle) {
    try { return read_kv(handle, [](llama_memory_t memory) { return llama_memory_trim(memory); }); } JNI_CATCH(env, 0)
}
