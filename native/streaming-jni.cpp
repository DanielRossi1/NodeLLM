#include "engine.hpp"
#include "jni-guard.hpp"
#include <vector>

/** Load mode, streamed-weight diagnostics and budget in the order of diagnostic_fields(); zeros where a value does not apply. */
extern "C" JNIEXPORT jlongArray JNICALL
Java_nodellm_android_NativeBackend_nativePrefetchStats(JNIEnv *env, jobject, jlong handle) {
    try {
        const Engine *engine = handle ? reinterpret_cast<Engine *>(handle) : nullptr;
        StreamDiagnostics diagnostics = engine && engine->streamed ? engine->streamed->diagnostics() : StreamDiagnostics{};
        diagnostics.load_mode = engine ? static_cast<uint64_t>(engine->load_mode) : 0;
        diagnostics.budget_bytes = engine ? engine->streaming_budget : 0;
        const auto fields = diagnostic_fields(diagnostics);
        std::vector<jlong> values(fields.begin(), fields.end());
        auto result = env->NewLongArray(kStreamDiagnosticsFields);
        if (result) env->SetLongArrayRegion(result, 0, kStreamDiagnosticsFields, values.data());
        return result;
    } JNI_CATCH(env, nullptr)
}
