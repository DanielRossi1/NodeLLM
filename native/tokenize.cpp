#include "prompt-tokens.hpp"
#include "jni-guard.hpp"

// Client text tokenizes without special parsing; detokenize never emits control-token text.
extern "C" JNIEXPORT jintArray JNICALL
Java_nodellm_android_NativeBackend_nativeTokenize(JNIEnv *env, jobject, jlong handle, jbyteArray text, jboolean addSpecial) {
    try {
        if (!handle) throw std::runtime_error("Model missing");
        return to_int_array(env, tokenize_untrusted(*reinterpret_cast<Engine *>(handle), bytes(env, text), addSpecial));
    } JNI_CATCH(env, nullptr)
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_nodellm_android_NativeBackend_nativeDetokenize(JNIEnv *env, jobject, jlong handle, jintArray tokens) {
    try {
        if (!handle || !tokens) throw std::runtime_error("Model missing");
        const jsize count = env->GetArrayLength(tokens);
        std::vector<llama_token> values(static_cast<size_t>(count));
        if (count > 0) env->GetIntArrayRegion(tokens, 0, count, values.data());
        const auto text = detokenize_visible(*reinterpret_cast<const Engine *>(handle), values);
        auto result = env->NewByteArray(static_cast<jsize>(text.size()));
        if (result && !text.empty()) env->SetByteArrayRegion(result, 0, static_cast<jsize>(text.size()), reinterpret_cast<const jbyte *>(text.data()));
        return result;
    } JNI_CATCH(env, nullptr)
}
