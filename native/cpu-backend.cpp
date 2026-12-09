// Loads the best CPU backend variant packaged with the app, using ggml's own per-variant scoring.
// Android keeps native libraries inside the APK, so variants are opened by name instead of by
// scanning nativeLibraryDir; the caller lists the names it found in the installed package.
#include "engine.hpp"
#include "llama-log.hpp"
#include "cpu-variant-pick.hpp"
#include "ggml-backend.h"
#include <dlfcn.h>
#include <mutex>
#include <stdexcept>
#include <string>
#include "jni-guard.hpp"

typedef int (*variant_score_t)(void);

static std::string variant_name(const std::string &library) {
    auto name = library;
    if (name.rfind("libggml-cpu-", 0) == 0) name = name.substr(12);
    if (name.size() > 3 && name.compare(name.size() - 3, 3, ".so") == 0) name.resize(name.size() - 3);
    return name;
}

extern "C" JNIEXPORT jstring JNICALL
Java_nodellm_android_CpuBackend_nativeLoad(JNIEnv *env, jobject, jobjectArray libraries) {
    static std::mutex guard;
    static std::string report;
    install_llama_log(); // ggml logs variant selection while the libraries are opened below
    std::lock_guard<std::mutex> lock(guard);
    if (!report.empty()) return env->NewStringUTF(report.c_str());
    try {
        if (!libraries) throw std::runtime_error("CPU backend library list missing");
        std::string best, scores;
        int best_score = 0;
        const jsize count = env->GetArrayLength(libraries);
        for (jsize index = 0; index < count; ++index) {
            auto value = static_cast<jstring>(env->GetObjectArrayElement(libraries, index));
            if (!value || env->ExceptionCheck()) throw std::runtime_error("CPU backend library name missing");
            const char *chars = env->GetStringUTFChars(value, nullptr);
            if (!chars) { env->DeleteLocalRef(value); throw std::runtime_error("CPU backend library name unavailable"); }
            std::string library(chars);
            env->ReleaseStringUTFChars(value, chars); env->DeleteLocalRef(value);
            if (library.find_first_of("/\"\\") != std::string::npos || library.rfind("libggml-cpu-", 0) != 0)
                throw std::runtime_error("Invalid CPU backend library name");
            int score = -1;
            if (void *handle = dlopen(library.c_str(), RTLD_NOW | RTLD_LOCAL)) {
                auto function = reinterpret_cast<variant_score_t>(dlsym(handle, "ggml_backend_score"));
                score = function ? function() : 0;
                dlclose(handle);
            }
            scores += (scores.empty() ? "" : ",") + ("\"" + variant_name(library) + "\":" + std::to_string(score));
            if (prefers_cpu_variant(score, library, best_score, best)) { best_score = score; best = library; }
        }
        if (best.empty()) throw std::runtime_error("No CPU backend variant is compatible with this processor");
        ggml_backend_reg_t reg = ggml_backend_load(best.c_str());
        if (!reg) throw std::runtime_error("CPU variant cannot be loaded: " + best);
        std::string features;
        auto get_features = reinterpret_cast<ggml_backend_get_features_t>(ggml_backend_reg_get_proc_address(reg, "ggml_backend_get_features"));
        for (auto *feature = get_features ? get_features(reg) : nullptr; feature && feature->name; ++feature)
            features += (features.empty() ? "" : ",") + ("\"" + std::string(feature->name) + "\":\"" + std::string(feature->value) + "\"");
        report = "{\"variant\":\"" + variant_name(best) + "\",\"score\":" + std::to_string(best_score) +
                 ",\"scores\":{" + scores + "},\"features\":{" + features + "}}";
        return env->NewStringUTF(report.c_str());
    } JNI_CATCH(env, nullptr)
}
