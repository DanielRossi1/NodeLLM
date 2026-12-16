#include "engine.hpp"
#include "jni-guard.hpp"
#include "prefix-snapshot-file.hpp"

namespace {
// The tag becomes part of a file name: only lowercase hex, so no separator or traversal can reach the path.
bool hex_tag(const std::string &tag) {
    return !tag.empty() && tag.size() <= 32 && tag.find_first_not_of("0123456789abcdef") == std::string::npos;
}
} // namespace

/** Sets the disk directory and model tag of the prefix cache; an empty directory keeps snapshots in RAM only. */
extern "C" JNIEXPORT void JNICALL
Java_nodellm_android_NativeBackend_nativeConfigurePrefixCache(JNIEnv *env, jobject, jlong handle, jbyteArray directory, jbyteArray model_tag) {
    try {
        if (!handle) throw std::runtime_error("Model missing");
        auto &engine = *reinterpret_cast<Engine *>(handle);
        const std::string path = bytes(env, directory);
        const std::string tag = bytes(env, model_tag);
        if (!path.empty() && !hex_tag(tag)) throw std::runtime_error("Invalid prefix cache model tag");
        engine.prefix.directory = path;
        engine.prefix.model_tag = tag;
        engine.prefix.memory.clear();
    } JNI_CATCH_VOID(env)
}

/** Deletes the snapshot files of one model tag under [directory], e.g. when the model leaves the library. Returns the files removed. */
extern "C" JNIEXPORT jint JNICALL
Java_nodellm_android_NativeBackend_nativeRemovePrefixFiles(JNIEnv *env, jobject, jbyteArray directory, jbyteArray model_tag) {
    try {
        const std::string path = bytes(env, directory);
        const std::string tag = bytes(env, model_tag);
        if (path.empty() || !hex_tag(tag)) throw std::runtime_error("Invalid prefix cache model tag");
        return remove_prefix_files_of(path, tag);
    } JNI_CATCH(env, 0)
}

/** [bytes in RAM, entries in RAM, RAM hits, disk hits, misses, disk saves]; diagnostic only. */
extern "C" JNIEXPORT jlongArray JNICALL
Java_nodellm_android_NativeBackend_nativePrefixStats(JNIEnv *env, jobject, jlong handle) {
    try {
        if (!handle) throw std::runtime_error("Model missing");
        const auto &cache = reinterpret_cast<Engine *>(handle)->prefix;
        const jlong values[] = {static_cast<jlong>(cache.memory.bytes()), static_cast<jlong>(cache.memory.entries()),
            cache.memory_hits, cache.disk_hits, cache.misses, cache.disk_saves};
        auto result = env->NewLongArray(6);
        if (result) env->SetLongArrayRegion(result, 0, 6, values);
        return result;
    } JNI_CATCH(env, nullptr)
}
