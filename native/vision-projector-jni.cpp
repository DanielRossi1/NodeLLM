// JNI of the projector (native/vision-projector.hpp): load probe, attach/detach to the loaded model, image token count.
// Kotlin side: VisionProjectorProbe.kt and VisionRuntime.kt.
#include "engine.hpp"
#include "batch-engine.hpp"
#include "image-prompt.hpp"
#include "vision-projector.hpp"
#include "jni-guard.hpp"
#include <stdexcept>
#include <string>

namespace {
jstring text(JNIEnv *env, const std::string &value) { return env->NewStringUTF(value.c_str()); }

/** [error, loaded, vision, audio, mrope, projectorType, projectionDim, fileBytes, initMs, rssDeltaBytes], all strings. */
jobjectArray report_fields(JNIEnv *env, const ProjectorReport &report) {
    const std::string flag[] = {report.loaded ? "1" : "0", report.vision ? "1" : "0", report.audio ? "1" : "0", report.mrope ? "1" : "0"};
    const std::string fields[] = {report.error, flag[0], flag[1], flag[2], flag[3], report.projector_type, std::to_string(report.projection_dim),
                                  std::to_string(report.file_bytes), std::to_string(report.init_ms), std::to_string(report.rss_delta_bytes)};
    auto result = env->NewObjectArray(10, env->FindClass("java/lang/String"), nullptr);
    for (jsize index = 0; index < 10; index++) env->SetObjectArrayElement(result, index, text(env, fields[index]));
    return result;
}

Engine &engine_of(jlong handle) {
    if (!handle) throw std::runtime_error("Model missing");
    return *reinterpret_cast<Engine *>(handle);
}

/** Runs [work] with no decode in flight: under the lane group's exclusive section when parallel lanes exist. */
template <typename Work> void exclusively(Engine &engine, Work work) { if (engine.batch) engine.batch->group().exclusive(work); else work(); }
}  // namespace

/** A refused projector is an error string, not an exception; the language model stays loaded and usable either way. */
extern "C" JNIEXPORT jobjectArray JNICALL
Java_nodellm_android_VisionProjectorProbe_nativeProbe(JNIEnv *env, jobject, jlong handle, jbyteArray path) {
    try {
        auto &engine = engine_of(handle);
        const std::string file = bytes(env, path);
        ProjectorReport report;
        exclusively(engine, [&] { report = probe_projector(file, engine.model.get(), engine.threads_batch); });
        return report_fields(env, report);
    } JNI_CATCH(env, nullptr)
}

/** Attaches the projector to the loaded model (replacing an earlier one). On failure nothing is attached and the text model is untouched. */
extern "C" JNIEXPORT jobjectArray JNICALL
Java_nodellm_android_VisionRuntime_nativeAttach(JNIEnv *env, jobject, jlong handle, jbyteArray path, jint maxImageTokens) {
    try {
        auto &engine = engine_of(handle);
        const std::string file = bytes(env, path);
        ProjectorReport report;
        exclusively(engine, [&] {
            engine.vision.reset();
            std::unique_ptr<VisionContext> vision;
            report = open_projector(file, engine.model.get(), engine.threads_batch, maxImageTokens, &engine.runtime.abort, &vision);
            if (!engine.streaming && !engine.gpu && vision) engine.vision = std::move(vision);
            else if (vision) report.error = "Images need the single-sequence CPU engine with resident weights.";
        });
        return report_fields(env, report);
    } JNI_CATCH(env, nullptr)
}

extern "C" JNIEXPORT jboolean JNICALL
Java_nodellm_android_VisionRuntime_nativeDetach(JNIEnv *, jobject, jlong handle) {
    if (!handle) return JNI_FALSE;
    auto &engine = *reinterpret_cast<Engine *>(handle);
    exclusively(engine, [&] { engine.vision.reset(); });
    return JNI_TRUE;
}

/** Sizes the embedding cache (0 turns it off and frees it) and switches KV reuse between the steps of an image chat; false when nothing is attached. */
extern "C" JNIEXPORT jboolean JNICALL
Java_nodellm_android_VisionRuntime_nativeConfigureReuse(JNIEnv *, jobject, jlong handle, jlong embeddingBytes, jboolean reuseKv) {
    if (!handle) return JNI_FALSE;
    auto &engine = *reinterpret_cast<Engine *>(handle);
    bool attached = false;
    exclusively(engine, [&] {
        if (!engine.vision) return;
        engine.vision->embeddings.set_capacity(embeddingBytes < 0 ? 0 : static_cast<size_t>(embeddingBytes));
        engine.vision->reuse_kv = reuseKv == JNI_TRUE;
        if (!engine.vision->reuse_kv) engine.cache.clear();  // kept image cells are never reused again: drop them with their memory
        attached = true;
    });
    return attached ? JNI_TRUE : JNI_FALSE;
}

/** Tokens the prepared image [png] takes in the prompt, or -1 when no projector is attached. Preprocesses only, no encode. */
extern "C" JNIEXPORT jint JNICALL
Java_nodellm_android_VisionRuntime_nativeImageTokens(JNIEnv *env, jobject, jlong handle, jbyteArray png) {
    try {
        auto &engine = engine_of(handle);
        if (!engine.vision) return -1;
        return static_cast<jint>(count_image_tokens(engine, bytes(env, png)));
    } JNI_CATCH(env, -1)
}
