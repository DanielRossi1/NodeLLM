#include "engine.hpp"
#include "jni-messages.hpp"
#include "jni-guard.hpp"

// Generation and the diagnostic logits probe; options arrive as one NativeGenerateRequest object.
extern "C" JNIEXPORT jintArray JNICALL
Java_nodellm_android_NativeBackend_nativeGenerate(JNIEnv *env, jobject, jlong handle, jobjectArray roles,
                                                 jobjectArray contents, jobject callback, jobject request_object) {
    try {
        if (!handle || !callback) throw std::runtime_error("Model or callback missing");
        auto [role_values, content_values] = read_messages(env, roles, contents);
        auto &engine = *reinterpret_cast<Engine *>(handle);
        if (engine.batch) throw std::runtime_error("Use the parallel lanes: this model was loaded with parallel requests");
        auto request = read_generate_request(env, request_object);
        prepare_generate_request(request, engine.context_size);
        const auto stats = generate(env, engine, role_values, content_values, request, callback);
        if (env->ExceptionCheck()) return nullptr;
        const jint values[] = {stats.prompt_tokens, stats.completion_tokens, stats.reason, stats.reused_tokens,
            stats.prompt_fallback, stats.prefill_ms, stats.decode_ms, stats.reasoning_tokens, stats.major_faults, stats.prefix_source,
            stats.prefill_major_faults, stats.decode_major_faults, stats.prefix_boundary};
        static_assert(sizeof(values) / sizeof(values[0]) == kGenerationStatsFields);
        auto result = env->NewIntArray(kGenerationStatsFields);
        if (result) env->SetIntArrayRegion(result, 0, kGenerationStatsFields, values);
        return result;
    } JNI_CATCH(env, nullptr)
}

// Diagnostic-only JNI boundary: no HTTP route and no model/configuration mutation.
extern "C" JNIEXPORT jfloatArray JNICALL
Java_nodellm_android_NativeBackend_nativePromptLogits(JNIEnv *env, jobject, jlong handle,
                                                      jobjectArray roles, jobjectArray contents, jobject callback) {
    try {
        if (!handle || !callback) throw std::runtime_error("Model or callback missing");
        auto [role_values, content_values] = read_messages(env, roles, contents);
        if (reinterpret_cast<Engine *>(handle)->batch) throw std::runtime_error("Logits probe is unavailable with parallel requests");
        GenerateRequest request;
        request.maximum_tokens = 1;
        request.temperature = 0;
        request.top_p = 0.9f;
        std::vector<float> logits;
        generate(env, *reinterpret_cast<Engine *>(handle), role_values, content_values, request, callback, &logits);
        if (env->ExceptionCheck()) return nullptr;
        auto result = env->NewFloatArray(logits.size());
        if (result) env->SetFloatArrayRegion(result, 0, logits.size(), logits.data());
        return result;
    } JNI_CATCH(env, nullptr)
}
