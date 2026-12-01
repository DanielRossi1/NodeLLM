#include <jni.h>
#include <string>
#include "js-sandbox.hpp"

// JNI entry of the JavaScript sandbox. The source and the project frame (empty for plain code) arrive as UTF-8 bytes.
extern "C" JNIEXPORT jstring JNICALL
Java_nodellm_android_SandboxNative_run(JNIEnv *env, jobject, jbyteArray bytes, jbyteArray frameBytes) {
    try {
    const auto size = env->GetArrayLength(bytes);
    if (size > 32768) return env->NewStringUTF("ERROR\nCodice oltre 32 KiB");
    std::string source(size, '\0');
    env->GetByteArrayRegion(bytes, 0, size, reinterpret_cast<jbyte *>(source.data()));
    const auto frameSize = frameBytes ? env->GetArrayLength(frameBytes) : 0;
    if (frameSize > NODELLM_MODULE_FRAME_BYTES) return env->NewStringUTF("ERROR\nProject files for this run are too large");
    std::string frame(frameSize, '\0');
    if (frameSize) env->GetByteArrayRegion(frameBytes, 0, frameSize, reinterpret_cast<jbyte *>(frame.data()));
    NodeModules modules{};
    if (frameSize && nodellm_modules_parse(frame.data(), frame.size(), &modules) != 0) return env->NewStringUTF("ERROR\nProject files for this run are malformed");
    const auto output = nodellm_js_run(source, modules.count ? &modules : nullptr);
    // Convert UTF-8 using Java's decoder; NewStringUTF would corrupt supplementary Unicode.
    jbyteArray data = env->NewByteArray(output.size());
    env->SetByteArrayRegion(data, 0, output.size(), reinterpret_cast<const jbyte *>(output.data()));
    jclass strings = env->FindClass("java/lang/String");
    jmethodID constructor = env->GetMethodID(strings, "<init>", "([BLjava/lang/String;)V");
    jstring charset = env->NewStringUTF("UTF-8");
    return static_cast<jstring>(env->NewObject(strings, constructor, data, charset));
    } catch (...) { return env->NewStringUTF("ERROR\nSandbox failed unexpectedly."); } // sandbox stays free of llama headers
}
