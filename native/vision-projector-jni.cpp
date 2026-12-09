// JNI of the projector load probe (native/vision-projector.hpp). Kotlin side: VisionProjectorProbe.kt.
#include "engine.hpp"
#include "batch-engine.hpp"
#include "vision-projector.hpp"
#include "jni-guard.hpp"
#include <stdexcept>
#include <string>

namespace {
jstring text(JNIEnv *env, const std::string &value) { return env->NewStringUTF(value.c_str()); }
}  // namespace

/** [error, loaded, vision, audio, mrope, projectorType, projectionDim, fileBytes, initMs, rssDeltaBytes], all strings.
 *  A refused projector is an error string, not an exception; the language model stays loaded and usable either way. */
extern "C" JNIEXPORT jobjectArray JNICALL
Java_nodellm_android_VisionProjectorProbe_nativeProbe(JNIEnv *env, jobject, jlong handle, jbyteArray path) {
    try {
        if (!handle) throw std::runtime_error("Model missing");
        auto &engine = *reinterpret_cast<Engine *>(handle);
        const std::string file = bytes(env, path);
        ProjectorReport report;
        auto run = [&] { report = probe_projector(file, engine.model.get(), engine.threads_batch); };
        if (engine.batch) engine.batch->group().exclusive(run); else run();
        const std::string flag[] = {report.loaded ? "1" : "0", report.vision ? "1" : "0", report.audio ? "1" : "0", report.mrope ? "1" : "0"};
        const std::string fields[] = {report.error, flag[0], flag[1], flag[2], flag[3], report.projector_type, std::to_string(report.projection_dim),
                                      std::to_string(report.file_bytes), std::to_string(report.init_ms), std::to_string(report.rss_delta_bytes)};
        auto result = env->NewObjectArray(10, env->FindClass("java/lang/String"), nullptr);
        for (jsize index = 0; index < 10; index++) env->SetObjectArrayElement(result, index, text(env, fields[index]));
        return result;
    } JNI_CATCH(env, nullptr)
}
