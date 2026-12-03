#include "prompt-tokens.hpp"
#include "jni-messages.hpp"
#include "jni-guard.hpp"
#include "batch-engine.hpp"
#include <mutex>

// Token ids of the rendered prompt, produced by the same template and segmentation as generation; no decode or KV change.
extern "C" JNIEXPORT jintArray JNICALL
Java_nodellm_android_NativeBackend_nativePromptTokens(JNIEnv *env, jobject, jlong handle,
                                                     jobjectArray roles, jobjectArray contents,
                                                     jbyteArray tools, jboolean thinking) {
    try {
        if (!handle) throw std::runtime_error("Model missing");
        auto [role_values, content_values] = read_messages(env, roles, contents);
        auto &engine = *reinterpret_cast<Engine *>(handle);
        // Parallel lanes render prompts on their own threads; the template and the lazy prompt controls are shared.
        std::unique_lock<std::mutex> lock;
        if (engine.batch) lock = std::unique_lock<std::mutex>(engine.batch->prompt_mutex);
        return to_int_array(env, measure_prompt(engine, role_values, content_values, bytes(env, tools), thinking).tokens);
    } JNI_CATCH(env, nullptr)
}
