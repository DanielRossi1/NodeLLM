#include "engine.hpp"
#include <stdexcept>
#include "jni-guard.hpp"

// Instrumentation-only numerical probe: no gateway endpoint and no model/context mutation.
extern "C" JNIEXPORT jint JNICALL
Java_nodellm_android_NativeBackend_nativeSamplingProbe(JNIEnv *env, jobject, jlong handle, jint top_k,
                                                      jfloat min_p, jfloat penalty, jint last_n, jboolean repeated) {
    try {
        if (!handle) throw std::runtime_error("Model missing");
        const auto &engine = *reinterpret_cast<Engine *>(handle);
        const auto *vocab = llama_model_get_vocab(engine.model.get());
        SamplingOptions options; options.top_k = top_k; options.min_p = min_p;
        options.repeat_penalty = penalty; options.repeat_last_n = last_n; options.seed = 42;
        auto sampler = make_sampler(vocab, repeated ? 0 : 1, 1, options);
        if (repeated) llama_sampler_accept(sampler.get(), 0);
        llama_token_data tokens[] = {{0,3,0},{1,2,0},{2,0,0},{3,-1,0}};
        llama_token_data_array values{tokens,4,-1,false};
        llama_sampler_apply(sampler.get(), &values);
        if (values.selected < 0 || values.selected >= static_cast<int64_t>(values.size))
            throw std::runtime_error("Sampler did not select a token");
        return values.data[values.selected].id;
    } JNI_CATCH(env, -1)
}
