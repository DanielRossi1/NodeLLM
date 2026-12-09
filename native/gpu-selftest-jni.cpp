#include "engine.hpp"
#include "gpu-selftest.hpp"
#include "jni-guard.hpp"

extern "C" JNIEXPORT jstring JNICALL
Java_nodellm_android_GpuSelfTestNative_nativeRun(JNIEnv *env, jobject, jbyteArray path, jint threads, jint prompt_count, jint decode_count) {
    try {
        return env->NewStringUTF(run_gpu_self_test(bytes(env, path), threads, prompt_count, decode_count).c_str());
    } JNI_CATCH(env, nullptr)
}
