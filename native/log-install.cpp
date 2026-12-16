#include "llama-log.hpp"
#include "llama.h"
#include "log-filter.hpp"
#include "log-ring.hpp"
#include "jni-guard.hpp"
#include <jni.h>
#include <mutex>
#ifdef __ANDROID__
#include <android/log.h>
#endif

namespace {
constexpr size_t kCapacity = 200;

LogRing &ring() {
    static LogRing instance(kCapacity);
    return instance;
}

void route(ggml_log_level level, const char *text, void *) {
    auto decision = log_filter::classify(level, text);
    if (!decision.keep) return;
#ifdef __ANDROID__
    const bool warning = level >= GGML_LOG_LEVEL_WARN && !decision.benign;
    __android_log_print(warning ? ANDROID_LOG_WARN : ANDROID_LOG_INFO, "NodeLLM-llama", "%s", decision.text.c_str());
#endif
    ring().push(std::move(decision.text));
}
}  // namespace

void install_llama_log() {
    static std::once_flag once;
    std::call_once(once, [] { llama_log_set(route, nullptr); });
}

void clear_llama_log() { ring().clear(); }

void record_native_log(const std::string &line) {
#ifdef __ANDROID__
    __android_log_print(ANDROID_LOG_INFO, "NodeLLM-llama", "%s", line.c_str());
#endif
    ring().push(line);
}

std::vector<std::string> llama_log_lines() { return ring().snapshot(); }

extern "C" JNIEXPORT jobjectArray JNICALL
Java_nodellm_android_NativeBackend_nativeLogLines(JNIEnv *env, jobject) {
    try {
        const auto lines = llama_log_lines();
        auto string_class = env->FindClass("java/lang/String");
        auto result = env->NewObjectArray(static_cast<jsize>(lines.size()), string_class, nullptr);
        for (jsize index = 0; result && index < static_cast<jsize>(lines.size()); ++index)
            env->SetObjectArrayElement(result, index, env->NewStringUTF(lines[index].c_str()));
        return result;
    } JNI_CATCH(env, nullptr)
}
