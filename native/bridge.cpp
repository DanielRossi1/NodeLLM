#include "engine-mtp.hpp"
#include "output-head-policy.hpp"
#include "engine.hpp"
#include "kv-cache-types.hpp"
#include "streaming-setup.hpp"
#include "jni-messages.hpp"
#include <algorithm>
#include <mutex>
#include "llama-log.hpp"
#include "load-mode.hpp"
#include <utility>
#include <stdexcept>
#include "jni-guard.hpp"

static std::string special_piece(const llama_vocab *vocab, llama_token token) {
    if (token == LLAMA_TOKEN_NULL) return "";
    char buffer[256];
    int count = llama_token_to_piece(vocab, token, buffer, sizeof(buffer), 0, true);
    if (count < 0) throw std::runtime_error("Special token exceeds buffer");
    return std::string(buffer, count);
}

extern "C" JNIEXPORT jlong JNICALL
Java_nodellm_android_NativeBackend_nativeLoad(JNIEnv *env, jobject, jbyteArray path,
                                            jint context_size, jint threads, jint threads_batch, jint cache_type, jboolean streaming,
                                            jint batch_size, jint micro_batch_size, jlong streaming_reserve, jboolean weights_in_ram) {
    try {
        if (context_size < 128 || context_size > 32768 || threads < 1 || threads > 32 || threads_batch < 1 || threads_batch > 32) // RuntimeLimits.MAX_CONTEXT
            throw std::runtime_error("Invalid context size or thread count");
        if (batch_size < 32 || batch_size > 2048 || micro_batch_size < 32 || micro_batch_size > batch_size)
            throw std::runtime_error("Invalid batch sizes"); // BatchPlanning in core
        install_llama_log();
        clear_llama_log();
        static std::once_flag initialized;
        std::call_once(initialized, [] { llama_backend_init(); });
        auto engine = std::make_unique<Engine>();
        if (!kv_cache_type_accepted(cache_type)) throw std::runtime_error("Invalid KV cache format");
        engine->cache_type = cache_type;
        engine->streaming = streaming;
        engine->batch_size = batch_size;
        engine->micro_batch_size = micro_batch_size;
        auto params = llama_model_default_params();
        params.n_gpu_layers = 0;
        // Streaming keeps the weights in the mmap-ed default CPU buffer; the repack buffer would copy them into anonymous RAM.
        params.use_extra_bufts = !streaming;
        // Master option for resident loads: use_mmap off, so the weights are read into anonymous memory (no evictable file pages).
        const bool anonymous_weights = !streaming && weights_in_ram;
        if (anonymous_weights) params.load_mode = LLAMA_LOAD_MODE_NONE;
        const std::string model_path = bytes(env, path);
        std::unique_ptr<StreamedWeights> streamed;
        engine->load_mode = streaming ? LoadMode::PlainMmap : LoadMode::Resident;
        if (streaming) { // Explicit MMAP: no mlock, no populate; streamed tensors never touch the mapping.
            params.load_mode = LLAMA_LOAD_MODE_MMAP;
            params.mmap_prefetch = false;
            if (streaming_reserve < 0) throw std::runtime_error("Streaming needs a known KV size for this model");
            auto setup = open_streamed_weights(model_path, kStreamingMarginBytes, static_cast<uint64_t>(streaming_reserve));
            record_native_log(setup.decision); // logcat and the runtime diagnostics show the mode chosen for this load
            engine->load_mode = setup.mode;
            engine->streaming_budget = setup.budget_bytes;
            streamed = std::move(setup.weights);
            if (streamed) {
                params.tensor_preset = StreamedWeights::tensor_preset;
                params.tensor_preset_user_data = streamed.get();
            }
        }
        apply_output_head_policy(streaming);
        // The MTP block (Qwen3.5 NextN) feeds speculative drafts; resident loads only, files without it are unchanged.
        // MTP drafts are off by default: on the SM-A528B they win on repetitive text (x1.26-1.35) but lose on free text (x0.8).
        params.load_mtp = engine->mtp_head = kMtpDraftsEnabled && !streaming && gguf_has_mtp_head(model_path);
        record_native_log(load_request_line(engine->load_mode, !anonymous_weights, params.mmap_prefetch));
        engine->model.reset(llama_model_load_from_file(model_path.c_str(), params));
        if (!engine->model) throw std::runtime_error("Unable to load GGUF model");
        engine->streamed = std::move(streamed);
        const auto *source = llama_model_chat_template(engine->model.get(), nullptr);
        if (!source) throw std::runtime_error("Model has no chat template");
        engine->template_source = source;
        const auto *vocab = llama_model_get_vocab(engine->model.get());
        engine->prompt_template = std::make_unique<PromptTemplate>(source,
            special_piece(vocab, llama_vocab_bos(vocab)), special_piece(vocab, llama_vocab_eos(vocab)),
            llama_vocab_get_add_bos(vocab), llama_vocab_get_add_eos(vocab));
        engine->context_size = std::min(context_size, static_cast<int>(llama_model_n_ctx_train(engine->model.get())));
        engine->threads = threads;
        engine->threads_batch = threads_batch;
        const std::string batch_line = resolve_streamed_batches(*engine); // planned before the context, which F16 creates lazily
        if (!batch_line.empty()) record_native_log(batch_line);
        if (cache_type != GGML_TYPE_F16) {
            engine->context.reset(llama_init_from_model(engine->model.get(), context_params(*engine)));
            if (!engine->context) throw std::runtime_error("This model/runtime cannot allocate the selected KV format and context; use F16 or a smaller context");
        }
        return reinterpret_cast<jlong>(engine.release());
    } JNI_CATCH(env, 0)
}

extern "C" JNIEXPORT void JNICALL
Java_nodellm_android_NativeBackend_nativeClose(JNIEnv *env, jobject, jlong handle) {
    try {
        // Destruction joins the streaming reader and frees the context; a failure here must not unwind into the JVM.
        delete reinterpret_cast<Engine *>(handle);
    } JNI_CATCH_VOID(env)
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_nodellm_android_NativeBackend_nativeTemplate(JNIEnv *env, jobject, jlong handle) {
    try {
        if (!handle) return nullptr;
        const auto &source = reinterpret_cast<Engine *>(handle)->template_source;
        auto result = env->NewByteArray(source.size());
        if (result) env->SetByteArrayRegion(result, 0, source.size(), reinterpret_cast<const jbyte *>(source.data()));
        return result;
    } JNI_CATCH(env, nullptr)
}

extern "C" JNIEXPORT jintArray JNICALL
Java_nodellm_android_NativeBackend_nativeConfiguration(JNIEnv *env, jobject, jlong handle) {
    try {
        if (!handle) return nullptr;
        const auto &engine = *reinterpret_cast<Engine *>(handle);
        const jint values[] = {engine.context_size, engine.threads};
        auto result = env->NewIntArray(2);
        if (result) env->SetIntArrayRegion(result, 0, 2, values);
        return result;
    } JNI_CATCH(env, nullptr)
}

extern "C" JNIEXPORT jboolean JNICALL
Java_nodellm_android_NativeBackend_nativeReasoningPrefix(JNIEnv *env, jobject, jlong handle, jboolean thinking) {
    try {
        if (!handle) throw std::runtime_error("Model missing");
        const auto &engine = *reinterpret_cast<Engine *>(handle);
        auto prompt = engine.prompt_template->render({"system","user"},{"","Probe"},"[]",thinking);
        const auto last = prompt.find_last_not_of(" \n\r\t");
        if (last == std::string::npos) return false;
        prompt.resize(last+1);
        return prompt.size() >= 7 && prompt.compare(prompt.size()-7,7,"<think>") == 0;
    } JNI_CATCH(env, false)
}
