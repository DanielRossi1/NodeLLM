#include "engine-mtp.hpp"
#include "gpu-backend.hpp"
#include "gpu-load-policy.hpp"
#include "output-head-policy.hpp"
#include "engine.hpp"
#include "load-request.hpp"
#include "flash-attention-policy.hpp"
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
Java_nodellm_android_NativeBackend_nativeLoad(JNIEnv *env, jobject, jobject load_request) {
    try {
        const LoadRequest request = read_load_request(env, load_request);
        const int context_size = request.context_size, threads = request.threads, threads_batch = request.threads_batch;
        const bool streaming = request.streaming, weights_in_ram = request.weights_in_ram, gpu = request.gpu;
        const int batch_size = request.batch_size, micro_batch_size = request.micro_batch_size; const int64_t streaming_reserve = request.streaming_reserve;
        if (context_size < 128 || context_size > 1048576 || threads < 1 || threads > 32 || threads_batch < 1 || threads_batch > 32) // RuntimeLimits.MAX_CONTEXT
            throw std::runtime_error("Invalid context size or thread count");
        if (batch_size < 32 || batch_size > 2048 || micro_batch_size < 32 || micro_batch_size > batch_size)
            throw std::runtime_error("Invalid batch sizes"); // BatchPlanning in core
        install_llama_log();
        clear_llama_log();
        static std::once_flag initialized;
        std::call_once(initialized, [] { llama_backend_init(); });
        auto engine = std::make_unique<Engine>();
        const CpuCaps caps = CpuCaps::detect();
        if (!kv_cache_type_accepted(request.cache_k, caps) || !kv_cache_type_accepted(request.cache_v, caps))
            throw std::runtime_error("Invalid KV cache format");
        engine->flash_memory_guard = request.flash_memory_guard;
        engine->streaming = streaming;
        // GPU: every layer on the OpenCL device, F16 KV only, resident weights. Speculation and the two-pass head stay off (docs/inference-device.md).
        if (gpu) if (const char *refusal = gpu_load_refusal(streaming, request.cache_k == request.cache_v ? request.cache_k : -1, find_gpu_device() != nullptr)) throw std::runtime_error(refusal);
        engine->gpu = gpu;
        engine->batch_size = batch_size;
        engine->micro_batch_size = micro_batch_size;
        auto params = llama_model_default_params();
        params.devices = model_devices(gpu); // an explicit list: CPU loads never pick up a GPU module loaded earlier
        params.n_gpu_layers = gpu ? -1 : 0;
        // Streaming keeps the weights in the mmap-ed default CPU buffer; the repack buffer would copy them into anonymous RAM.
        params.use_extra_bufts = !streaming && !gpu;
        // Master option for resident loads: use_mmap off, so the weights are read into anonymous memory (no evictable file pages).
        const bool anonymous_weights = !streaming && weights_in_ram;
        if (anonymous_weights) params.load_mode = LLAMA_LOAD_MODE_NONE;
        const std::string model_path = request.path;
        std::unique_ptr<StreamedWeights> streamed;
        engine->load_mode = streaming ? LoadMode::PlainMmap : LoadMode::Resident;
        if (streaming) { // Explicit MMAP: no mlock, no populate; streamed tensors never touch the mapping.
            params.load_mode = LLAMA_LOAD_MODE_MMAP;
            if (streaming_reserve < 0) throw std::runtime_error("Streaming needs a known KV size for this model");
            auto setup = open_streamed_weights(model_path, kStreamingMarginBytes, static_cast<uint64_t>(streaming_reserve), request.placement);
            record_native_log(setup.decision); // logcat and the runtime diagnostics show the mode chosen for this load
            engine->load_mode = setup.mode;
            engine->streaming_budget = setup.budget_bytes;
            params.mmap_prefetch = setup.populate; // only a dense model that fits the page cache reads its mapping ahead
            streamed = std::move(setup.weights);
            if (streamed) {
                params.tensor_preset = StreamedWeights::tensor_preset;
                params.tensor_preset_user_data = streamed.get();
            }
        }
        const nodellm_options engine_options = output_head_options(streaming || gpu, request.mtp_draft_rows); // exact head only: the coarse pass is unverified on the GPU
        params.options = &engine_options; // copied while the model loads, never the process environment
        // The MTP block (Qwen3.5 NextN) feeds speculative drafts; resident loads only, files without it are unchanged.
        // Truncated draft head (mtp-draft-rows.hpp): bench on the SM-A528B, chat x1.2, code x1.5, JSON x2.0, all lossless.
        params.load_mtp = engine->mtp_head = request.mtp_drafts && !streaming && !gpu && gguf_has_mtp_head(model_path);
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
        choose_kv(*engine, request.cache_k, request.cache_v);
        const std::string batch_line = resolve_streamed_batches(*engine); // planned before the context, which F16 creates lazily
        if (!batch_line.empty()) record_native_log(batch_line);
        if (eager_context(*engine)) { // a GPU context is created now, so an init failure is a load failure the caller can retry on the CPU
            engine->context.reset(llama_init_from_model(engine->model.get(), context_params(*engine)));
            if (!engine->context) throw std::runtime_error("This model/runtime cannot allocate the selected KV format and context; use F16 or a smaller context" + std::string(gpu ? " (GPU)" : ""));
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
