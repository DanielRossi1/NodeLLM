// Opens the OpenCL ggml module and reports the GPU device. Nothing here allocates device memory or compiles kernels.
#include "engine.hpp"
#include "gpu-backend.hpp"
#include "llama-log.hpp"
#include <dlfcn.h>
#include <mutex>
#include <stdexcept>
#include <string>
#include "jni-guard.hpp"

static std::string quoted(const char *text) {
    std::string out = "\"";
    for (const char *c = text ? text : ""; *c; ++c) {
        if (*c == '"' || *c == '\\') out += '\\';
        out += (static_cast<unsigned char>(*c) < 0x20) ? ' ' : *c;
    }
    return out + "\"";
}

static std::string unavailable(const std::string &reason) { return "{\"available\":false,\"reason\":" + quoted(reason.c_str()) + "}"; }

static std::string text_of(JNIEnv *env, jstring value) {
    const char *chars = env->GetStringUTFChars(value, nullptr);
    if (!chars) throw std::runtime_error("GPU backend argument unavailable");
    std::string text(chars);
    env->ReleaseStringUTFChars(value, chars);
    return text;
}

typedef const char *(*driver_version_t)(ggml_backend_dev_t);

static std::string probe(const std::string &library, const std::string &cache_dir) {
    if (library != "libggml-opencl.so") throw std::runtime_error("Invalid GPU backend library name");
    void *loader = dlopen("libOpenCL.so", RTLD_NOW | RTLD_LOCAL);
    if (!loader) return unavailable("This phone has no OpenCL driver (libOpenCL.so is not available to apps).");
    dlclose(loader);
    if (!cache_dir.empty()) setenv("GGML_OPENCL_KERNEL_CACHE_DIR", cache_dir.c_str(), 1); // first compile otherwise costs tens of seconds
    ggml_backend_reg_t reg = ggml_backend_load(library.c_str());
    if (!reg) return unavailable("The OpenCL backend module could not be loaded.");
    ggml_backend_dev_t device = nullptr;
    for (size_t index = 0; index < ggml_backend_reg_dev_count(reg) && !device; ++index) {
        auto *candidate = ggml_backend_reg_dev_get(reg, index);
        if (ggml_backend_dev_type(candidate) == GGML_BACKEND_DEVICE_TYPE_GPU) device = candidate;
    }
    if (!device) return unavailable("The OpenCL driver reports no GPU device.");
    auto *driver = reinterpret_cast<driver_version_t>(ggml_backend_reg_get_proc_address(reg, "ggml_backend_opencl_driver_version"));
    size_t free_bytes = 0, total_bytes = 0;
    ggml_backend_dev_memory(device, &free_bytes, &total_bytes);
    return "{\"available\":true,\"device\":" + quoted(ggml_backend_dev_description(device)) + ",\"driver\":" +
           quoted(driver ? driver(device) : "") + ",\"memoryBytes\":" + std::to_string(total_bytes) + "}";
}

extern "C" JNIEXPORT jstring JNICALL
Java_nodellm_android_GpuBackend_nativeLoad(JNIEnv *env, jobject, jstring library, jstring cache_dir) {
    static std::mutex guard;
    static std::string report;
    install_llama_log(); // ggml logs the device while the module is opened
    std::lock_guard<std::mutex> lock(guard);
    try {
        if (report.empty()) report = probe(text_of(env, library), text_of(env, cache_dir));
        return env->NewStringUTF(report.c_str());
    } JNI_CATCH(env, nullptr)
}
