// JNI bridge to stable-diffusion.cpp (separate libnodellm-sd.so with its own ggml; see native/CMakeLists.txt).
// Handles are sd_ctx_t pointers to contexts created from single-file GGUF checkpoints.
#include <jni.h>
#include <android/log.h>
#include <cstring>
#include <string>
#include "stable-diffusion.h"

namespace {
std::string utf8(JNIEnv* env, jstring value) {
    if (!value) return "";
    const char* chars = env->GetStringUTFChars(value, nullptr);
    std::string out = chars ? chars : "";
    if (chars) env->ReleaseStringUTFChars(value, chars);
    return out;
}
void throwState(JNIEnv* env, const char* prefix) {
    const char* detail = sd_get_last_error();
    std::string message = prefix;
    if (detail && *detail) { message += ": "; message += detail; }
    jclass type = env->FindClass("java/lang/IllegalStateException");
    if (type) env->ThrowNew(type, message.c_str());
}
struct ProgressSink { JavaVM* vm = nullptr; jobject callback = nullptr; jmethodID method = nullptr; };
void onProgress(const sd_generation_progress_t* progress, void* userdata) {
    auto* sink = static_cast<ProgressSink*>(userdata);
    if (!sink || !sink->callback || !sink->method || !progress || progress->total <= 0) return;
    if (!progress->stage || std::strcmp(progress->stage, "sampling") != 0) return;
    JNIEnv* env = nullptr; bool attached = false;
    if (sink->vm && sink->vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK) {
        if (sink->vm->AttachCurrentThread(&env, nullptr) != JNI_OK) return;
        attached = true;
    }
    env->CallVoidMethod(sink->callback, sink->method, (jint)progress->completed, (jint)progress->total);
    if (attached) sink->vm->DetachCurrentThread();
}
void onLog(sd_log_level_t level, const char* text, void*) {
    if (level < SD_LOG_INFO || !text) return;
    __android_log_print(ANDROID_LOG_INFO, "NodeLLM-sd", "%s", text);
}
} // namespace

extern "C" {
JNIEXPORT jlong JNICALL Java_nodellm_android_DiffusionRuntime_nativeLoad(JNIEnv* env, jobject, jstring path, jint threads, jstring backend) {
    static bool logRegistered = false;
    if (!logRegistered) { sd_set_log_callback(onLog, nullptr, false); logRegistered = true; }
    sd_ctx_opt_t* opt = sd_ctx_opt_create();
    if (!opt) { throwState(env, "Image engine unavailable"); return 0; }
    std::string modelPath = utf8(env, path); std::string backendName = utf8(env, backend);
    sd_status_t status = sd_opt_set_string(opt, "model_path", modelPath.c_str());
    if (status == SD_STATUS_OK) status = sd_opt_set_int(opt, "n_threads", threads);
    if (status == SD_STATUS_OK && !backendName.empty()) status = sd_opt_set_string(opt, "backend", backendName.c_str());
    sd_ctx_t* ctx = nullptr;
    if (status == SD_STATUS_OK) status = sd_ctx_create(opt, &ctx);
    sd_opt_free(opt);
    if (status != SD_STATUS_OK || !ctx) { throwState(env, "Could not load the image model"); return 0; }
    if (!sd_ctx_supports_image_generation(ctx)) {
        sd_ctx_free(ctx);
        jclass type = env->FindClass("java/lang/IllegalArgumentException");
        if (type) env->ThrowNew(type, "This file is not a supported single-file image model (SD 1.x/SDXL GGUF with encoder and VAE).");
        return 0;
    }
    return reinterpret_cast<jlong>(ctx);
}
JNIEXPORT jboolean JNICALL Java_nodellm_android_DiffusionRuntime_nativeSupportsImage(JNIEnv*, jobject, jlong handle) {
    return handle && sd_ctx_supports_image_generation(reinterpret_cast<const sd_ctx_t*>(handle)) ? JNI_TRUE : JNI_FALSE;
}
JNIEXPORT void JNICALL Java_nodellm_android_DiffusionRuntime_nativeFree(JNIEnv*, jobject, jlong handle) {
    if (handle) sd_ctx_free(reinterpret_cast<sd_ctx_t*>(handle));
}
JNIEXPORT jstring JNICALL Java_nodellm_android_DiffusionRuntime_nativeVersionName(JNIEnv* env, jobject, jlong handle) {
    const char* name = handle ? sd_get_model_version_name(reinterpret_cast<const sd_ctx_t*>(handle)) : "Unknown";
    return env->NewStringUTF(name ? name : "Unknown");
}
JNIEXPORT jstring JNICALL Java_nodellm_android_DiffusionRuntime_nativeDevices(JNIEnv* env, jobject) {
    size_t need = sd_list_devices(nullptr, 0);
    if (need == 0) return env->NewStringUTF("");
    std::string buffer(need + 1, '\0');
    sd_list_devices(buffer.data(), buffer.size());
    return env->NewStringUTF(buffer.c_str());
}
JNIEXPORT void JNICALL Java_nodellm_android_DiffusionRuntime_nativeCancel(JNIEnv*, jobject, jlong handle) {
    if (handle) sd_cancel_generation(reinterpret_cast<sd_ctx_t*>(handle), SD_CANCEL_ALL);
}
JNIEXPORT jbyteArray JNICALL Java_nodellm_android_DiffusionRuntime_nativeGenerate(JNIEnv* env, jobject, jlong handle,
        jstring prompt, jstring negative, jint width, jint height, jint steps, jdouble cfg, jlong seed,
        jstring sampler, jstring scheduler, jobject callback) {
    auto* ctx = reinterpret_cast<sd_ctx_t*>(handle);
    if (!ctx) { throwState(env, "Image model is not loaded"); return nullptr; }
    sd_img_gen_opt_t* opt = sd_img_gen_opt_create();
    if (!opt) { throwState(env, "Image engine unavailable"); return nullptr; }
    std::string promptText = utf8(env, prompt); std::string negativeText = utf8(env, negative);
    std::string samplerText = utf8(env, sampler); std::string schedulerText = utf8(env, scheduler);
    sd_status_t status = sd_opt_set_string(opt, "prompt", promptText.c_str());
    if (status == SD_STATUS_OK && !negativeText.empty()) status = sd_opt_set_string(opt, "negative_prompt", negativeText.c_str());
    if (status == SD_STATUS_OK) status = sd_opt_set_int(opt, "width", width);
    if (status == SD_STATUS_OK) status = sd_opt_set_int(opt, "height", height);
    if (status == SD_STATUS_OK) status = sd_opt_set_int(opt, "seed", (int64_t)seed);
    if (status == SD_STATUS_OK) status = sd_opt_set_int(opt, "sample.steps", steps);
    if (status == SD_STATUS_OK) status = sd_opt_set_float(opt, "sample.guidance.txt_cfg", cfg);
    if (status == SD_STATUS_OK) status = sd_opt_set_string(opt, "sample.method", samplerText.c_str());
    if (status == SD_STATUS_OK) status = sd_opt_set_string(opt, "sample.scheduler", schedulerText.c_str());
    if (status == SD_STATUS_OK && (int64_t)width * height > 512 * 512) status = sd_opt_set_bool(opt, "vae_tiling.enabled", true);
    ProgressSink sink;
    const bool useProgress = callback != nullptr;
    if (useProgress) {
        env->GetJavaVM(&sink.vm);
        sink.callback = env->NewGlobalRef(callback);
        jclass cls = env->GetObjectClass(callback);
        sink.method = cls ? env->GetMethodID(cls, "onProgress", "(II)V") : nullptr;
        if (cls) env->DeleteLocalRef(cls);
        if (!sink.method) { env->DeleteGlobalRef(sink.callback); sink.callback = nullptr; }
    }
    sd_result_t* result = nullptr;
    if (status == SD_STATUS_OK) {
        if (useProgress && sink.callback) {
            sd_progress_options_t options{};
            options.console_progress = false;
            options.preview.mode = nullptr;
            sd_ctx_set_progress_callback(ctx, onProgress, &sink, &options);
        }
        status = sd_generate_image(ctx, opt, &result);
        if (useProgress && sink.callback) {
            sd_ctx_set_progress_callback(ctx, nullptr, nullptr, nullptr);
            env->DeleteGlobalRef(sink.callback);
        }
    }
    sd_opt_free(opt);
    if (status == SD_STATUS_CANCELLED) { sd_result_free(result); return nullptr; }
    if (status != SD_STATUS_OK || !result) {
        sd_result_free(result);
        throwState(env, status == SD_STATUS_OUT_OF_MEMORY ? "Image generation ran out of memory" : "Image generation failed");
        return nullptr;
    }
    jbyteArray out = nullptr;
    if (sd_result_get_image_count(result) > 0) {
        const sd_tensor_t* image = sd_result_get_image(result, 0);
        const void* data = image ? sd_tensor_data(image) : nullptr;
        size_t bytes = image ? sd_tensor_byte_size(image) : 0;
        if (data && bytes > 0) {
            out = env->NewByteArray((jsize)bytes);
            if (out) env->SetByteArrayRegion(out, 0, (jsize)bytes, reinterpret_cast<const jbyte*>(data));
        }
    }
    sd_result_free(result);
    if (!out) throwState(env, "Image generation produced no image");
    return out;
}
} // extern "C"
