#include "load-request.hpp"
#include <stdexcept>

// The Kotlin class owns the field names and signatures (NativeLoadRequest.kt).
static jfieldID field(JNIEnv *env, jobject object, const char *name, const char *signature) {
    const jfieldID id = env->GetFieldID(env->GetObjectClass(object), name, signature);
    if (!id) { env->ExceptionClear(); throw std::runtime_error("Load request field missing"); }
    return id;
}

LoadRequest read_load_request(JNIEnv *env, jobject object) {
    if (!object) throw std::runtime_error("Load request missing");
    const auto integer = [&](const char *name) { return env->GetIntField(object, field(env, object, name, "I")); };
    const auto flag = [&](const char *name) { return env->GetBooleanField(object, field(env, object, name, "Z")) == JNI_TRUE; };
    LoadRequest request;
    auto path = static_cast<jbyteArray>(env->GetObjectField(object, field(env, object, "path", "[B")));
    if (!path) throw std::runtime_error("Load request without a model path");
    const auto length = env->GetArrayLength(path);
    request.path.assign(static_cast<size_t>(length), '\0');
    env->GetByteArrayRegion(path, 0, length, reinterpret_cast<jbyte *>(request.path.data()));
    env->DeleteLocalRef(path);
    request.context_size = integer("contextSize");
    request.threads = integer("threads");
    request.threads_batch = integer("threadsBatch");
    request.cache_k = integer("cacheK");
    request.cache_v = integer("cacheV");
    request.batch_size = integer("batch");
    request.micro_batch_size = integer("microBatch");
    request.streaming = flag("streaming");
    request.weights_in_ram = flag("weightsInRam");
    request.gpu = flag("gpu");
    request.flash_memory_guard = flag("flashMemoryGuard");
    request.mtp_drafts = flag("mtpDrafts");
    request.mtp_draft_rows = integer("mtpDraftRows");
    request.placement = integer("placement");
    request.streaming_reserve = env->GetLongField(object, field(env, object, "streamingReserve", "J"));
    return request;
}
