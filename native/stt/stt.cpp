#include "stt.h"
#include "audio_ctx.h"
#include "cancel_epoch.h"
#include "repetition.h"
#include <atomic>
#include <chrono>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <mutex>
#include <string>
#include <thread>
#include <vector>
#include "whisper.h"

struct nodellm_stt {
    whisper_context* context = nullptr;
    int threads = 4;
    std::mutex run;                 // one whisper_full at a time per context
    CancelEpoch cancelEpoch;        // see cancel_epoch.h
    // Decoding and VAD settings; fixed once the first transcription has started (whisper caches the VAD context per state).
    int beamSize = 1;
    std::string vadModelPath;
    whisper_vad_params vadParams = whisper_vad_default_params();
    int dynamicAudioCtx = 0;
    int audioCtxMargin = 0;
    int audioCtxMin = 0;
    float shortClipMaxSeconds = 0.0f;
    int fixedAudioCtx = 0;
    int shortClipFallback = 0;
    bool used = false;
};

namespace {
// Token budget of a fast-path decode: generous for the fastest speech (about 13 tokens per second in Italian).
constexpr double kMaxTokensPerSecond = 16.0;
constexpr int kTokenSlack = 24;

void setError(char* out, size_t size, const std::string& message) {
    if (!out || size == 0) return;
    std::snprintf(out, size, "%s", message.c_str());
}
int defaultThreads() {
    unsigned n = std::thread::hardware_concurrency();
    return n == 0 ? 4 : static_cast<int>(n < 4 ? n : 4);
}
void onLog(ggml_log_level level, const char* text, void*) {
    if (level < GGML_LOG_LEVEL_WARN || !text) return;
    std::fputs(text, stderr);
}
bool aborted(void* data) { return static_cast<CancelEpoch::Ticket*>(data)->cancelled(); }
bool encoderBegin(whisper_context*, whisper_state*, void* data) { return !aborted(data); }
// One whisper_full over the clip. fastPath: no timestamps, one segment, a token budget from the clip length and (unless the
// options keep it) no temperature fallback. audioCtx below the full window cuts the encoder to that many 20 ms positions.
int runWhisper(nodellm_stt* handle, const float* pcm, size_t samples, const char* language, int translate, int threads,
               const CancelEpoch::Ticket& cancel, int audioCtx, bool fastPath, double clipSeconds, bool useVad = true, int maxTokens = 0) {
    const bool beam = handle->beamSize >= 2;
    whisper_full_params params = whisper_full_default_params(beam ? WHISPER_SAMPLING_BEAM_SEARCH : WHISPER_SAMPLING_GREEDY);
    if (beam) params.beam_search.beam_size = handle->beamSize;
    params.n_threads = threads > 0 ? threads : handle->threads;
    params.print_progress = params.print_realtime = params.print_special = params.print_timestamps = false;
    params.translate = translate != 0;
    params.language = (language && *language) ? language : "auto";
    params.no_context = true;
    if (audioCtx < stt_window::kFullAudioCtx) params.audio_ctx = audioCtx;
    if (fastPath) {
        params.no_timestamps = true;       // segments carry text only; timestamps would cost decoder steps
        params.single_segment = true;      // one window holds the whole clip
        params.max_tokens = static_cast<int>(clipSeconds * kMaxTokensPerSecond) + kTokenSlack;  // bounds a runaway decode
        if (!handle->shortClipFallback) params.temperature_inc = 0.0f;  // no re-decodes at higher temperature
    }
    if (maxTokens > 0) params.max_tokens = maxTokens;
    params.encoder_begin_callback = encoderBegin;
    params.encoder_begin_callback_user_data = const_cast<CancelEpoch::Ticket*>(&cancel);
    params.abort_callback = aborted;
    params.abort_callback_user_data = const_cast<CancelEpoch::Ticket*>(&cancel);
    if (useVad && !handle->vadModelPath.empty()) {
        params.vad = true;
        params.vad_model_path = handle->vadModelPath.c_str();
        params.vad_params = handle->vadParams;
    }
    return whisper_full(handle->context, params, pcm, static_cast<int>(samples));
}

bool repeatsLastDecode(nodellm_stt* handle) {
    std::string text;
    const int count = whisper_full_n_segments(handle->context);
    for (int i = 0; i < count; i++) {
        const char* part = whisper_full_get_segment_text(handle->context, i);
        if (part) { text += part; text += ' '; }
    }
    return stt_window::hasRepeatedBlock(text);
}
bool readable(const std::string& path) {
    std::FILE* file = std::fopen(path.c_str(), "rb");
    if (!file) return false;
    std::fclose(file);
    return true;
}
}

extern "C" {
nodellm_stt* nodellm_stt_load(const char* model_path, int threads, char* error, size_t error_size) {
    if (!model_path || !*model_path) { setError(error, error_size, "Model path is empty"); return nullptr; }
    static std::once_flag logOnce;
    std::call_once(logOnce, [] { whisper_log_set(onLog, nullptr); });
    whisper_context_params params = whisper_context_default_params();
    params.use_gpu = false;  // CPU only until a device self-test proves an accelerator
    whisper_context* context = whisper_init_from_file_with_params(model_path, params);
    if (!context) { setError(error, error_size, std::string("Could not load the speech model: ") + model_path); return nullptr; }
    auto* handle = new nodellm_stt();
    handle->context = context;
    handle->threads = threads > 0 ? threads : defaultThreads();
    return handle;
}

int nodellm_stt_configure(nodellm_stt* handle, const nodellm_stt_options* options, char* error, size_t error_size) {
    if (!handle || !options) { setError(error, error_size, "Invalid speech options"); return -1; }
    std::lock_guard<std::mutex> guard(handle->run);
    if (handle->used) { setError(error, error_size, "Speech options are fixed after the first transcription; load a new model handle"); return -1; }
    const std::string vad = options->vad_model_path ? options->vad_model_path : "";
    if (!vad.empty() && !readable(vad)) { setError(error, error_size, "Could not read the VAD model: " + vad); return -1; }
    if (options->vad_threshold < 0.0f || options->vad_threshold > 1.0f || options->vad_min_speech_ms < 0 ||
        options->vad_min_silence_ms < 0 || options->vad_speech_pad_ms < 0 || options->vad_max_speech_s <= 0.0f) {
        setError(error, error_size, "Speech VAD settings are out of range"); return -1;
    }
    if (options->audio_ctx_margin < 0 || options->audio_ctx_min < 0 || options->audio_ctx_min > stt_window::kFullAudioCtx ||
        options->short_clip_max_s < 0.0f || options->fixed_audio_ctx < 0 || options->fixed_audio_ctx > stt_window::kFullAudioCtx) {
        setError(error, error_size, "Speech encoder window settings are out of range"); return -1;
    }
    handle->beamSize = options->beam_size;
    handle->vadModelPath = vad;
    handle->vadParams.threshold = options->vad_threshold;
    handle->vadParams.min_speech_duration_ms = options->vad_min_speech_ms;
    handle->vadParams.min_silence_duration_ms = options->vad_min_silence_ms;
    handle->vadParams.speech_pad_ms = options->vad_speech_pad_ms;
    handle->vadParams.max_speech_duration_s = options->vad_max_speech_s;
    handle->dynamicAudioCtx = options->dynamic_audio_ctx;
    handle->audioCtxMargin = options->audio_ctx_margin;
    handle->audioCtxMin = options->audio_ctx_min;
    handle->shortClipMaxSeconds = options->short_clip_max_s;
    handle->fixedAudioCtx = options->fixed_audio_ctx;
    handle->shortClipFallback = options->short_clip_fallback;
    return 0;
}

int nodellm_stt_transcribe(nodellm_stt* handle, const float* pcm, size_t samples, const char* language, int translate,
                           int threads, nodellm_stt_result* result, char* error, size_t error_size) {
    if (!handle || !pcm || samples == 0 || !result) { setError(error, error_size, "Invalid transcription arguments"); return -1; }
    if (samples > static_cast<size_t>(INT32_MAX)) { setError(error, error_size, "Audio is too long"); return -1; }
    std::memset(result, 0, sizeof(*result));
    // Read before queuing on the run mutex: a cancel() issued while this job waits for the slot still cancels it, and one
    // issued before submission belongs to an earlier job. The outcome is therefore never lost to the start of the call.
    const CancelEpoch::Ticket cancel = handle->cancelEpoch.submit();
    std::lock_guard<std::mutex> guard(handle->run);
    handle->used = true;
    // The window follows the clip handed in: whisper's own VAD only removes audio from it, so this is an upper bound that never
    // truncates speech. A clip longer than short_clip_max_s keeps the full window and the default decoding.
    const double clipSeconds = static_cast<double>(samples) / NODELLM_STT_SAMPLE_RATE;
    const bool fastPath = handle->fixedAudioCtx <= 0 && handle->dynamicAudioCtx != 0 && clipSeconds <= handle->shortClipMaxSeconds;
    int audioCtx = stt_window::kFullAudioCtx;
    if (handle->fixedAudioCtx > 0) audioCtx = handle->fixedAudioCtx;
    else if (fastPath) audioCtx = stt_window::dynamicAudioCtx(samples, handle->audioCtxMargin, handle->audioCtxMin);

    const auto started = std::chrono::steady_clock::now();
    int status = runWhisper(handle, pcm, samples, language, translate, threads, cancel, audioCtx, fastPath, clipSeconds);
    if (status == 0 && !cancel.cancelled() && fastPath && audioCtx < stt_window::kFullAudioCtx && repeatsLastDecode(handle)) {
        // A looping decode is the failure mode of a cut window: run the clip again with the full window and default decoding.
        audioCtx = stt_window::kFullAudioCtx;
        status = runWhisper(handle, pcm, samples, language, translate, threads, cancel, audioCtx, false, clipSeconds);
    }
    const auto elapsed = std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now() - started);
    if (cancel.cancelled()) { setError(error, error_size, "Transcription cancelled"); return 1; }
    if (status != 0) { setError(error, error_size, "whisper_full failed with status " + std::to_string(status)); return -1; }
    // With VAD and no speech, whisper_full returns 0 with no segments: the caller maps that to no speech.
    const int count = whisper_full_n_segments(handle->context);
    if (count > 0) {
        result->segments = static_cast<nodellm_stt_segment*>(std::calloc(static_cast<size_t>(count), sizeof(nodellm_stt_segment)));
        if (!result->segments) { setError(error, error_size, "Out of memory"); return -1; }
        result->segment_count = static_cast<size_t>(count);
        for (int i = 0; i < count; i++) {
            const char* part = whisper_full_get_segment_text(handle->context, i);
            const std::string text = part ? part : "";
            char* copy = static_cast<char*>(std::malloc(text.size() + 1));
            if (!copy) { nodellm_stt_result_free(result); setError(error, error_size, "Out of memory"); return -1; }
            std::memcpy(copy, text.c_str(), text.size() + 1);
            result->segments[i].text = copy;
            result->segments[i].no_speech_prob = whisper_full_get_segment_no_speech_prob(handle->context, i);
        }
    }
    const char* code = whisper_lang_str(whisper_full_lang_id(handle->context));
    if (code) std::snprintf(result->language, sizeof(result->language), "%s", code);
    result->audio_ms = static_cast<int64_t>(samples) * 1000 / NODELLM_STT_SAMPLE_RATE;
    result->processing_ms = elapsed.count();
    result->audio_ctx = audioCtx;
    return 0;
}

int nodellm_stt_warm(nodellm_stt* handle, int threads, char* error, size_t error_size) {
    if (!handle) { setError(error, error_size, "Invalid speech handle"); return -1; }
    const CancelEpoch::Ticket cancel = handle->cancelEpoch.submit();
    std::lock_guard<std::mutex> guard(handle->run);
    handle->used = true;
    // One second of silence through the real path first: with a VAD model whisper loads and caches the VAD context on this call and
    // finds no speech, so the encoder does not run. Then one second of very quiet deterministic noise without VAD, in the short-clip
    // window of a real utterance, so the encoder, the decoder, their buffers and the worker threads are touched the way a transcription does.
    constexpr size_t kWarmSamples = NODELLM_STT_SAMPLE_RATE;
    constexpr int kWarmMaxTokens = 4;
    std::vector<float> samples(kWarmSamples, 0.0f);
    int status = 0;
    if (!handle->vadModelPath.empty()) {
        status = runWhisper(handle, samples.data(), samples.size(), "", 0, threads, cancel, stt_window::kFullAudioCtx, false, 1.0);
    }
    if (status == 0 && !cancel.cancelled()) {
        uint32_t seed = 12345u;
        for (float& value : samples) { seed = seed * 1664525u + 1013904223u; value = (static_cast<int32_t>(seed >> 16) - 32768) * (0.002f / 32768.0f); }
        const bool fastPath = handle->fixedAudioCtx <= 0 && handle->dynamicAudioCtx != 0 && 1.0 <= handle->shortClipMaxSeconds;
        int audioCtx = stt_window::kFullAudioCtx;
        if (handle->fixedAudioCtx > 0) audioCtx = handle->fixedAudioCtx;
        else if (fastPath) audioCtx = stt_window::dynamicAudioCtx(samples.size(), handle->audioCtxMargin, handle->audioCtxMin);
        status = runWhisper(handle, samples.data(), samples.size(), "", 0, threads, cancel, audioCtx, fastPath, 1.0, false, kWarmMaxTokens);
    }
    if (cancel.cancelled()) return 1;
    if (status != 0) { setError(error, error_size, "whisper warm-up failed with status " + std::to_string(status)); return -1; }
    return 0;
}

void nodellm_stt_cancel(nodellm_stt* handle) { if (handle) handle->cancelEpoch.cancel(); }

void nodellm_stt_result_free(nodellm_stt_result* result) {
    if (!result) return;
    for (size_t i = 0; i < result->segment_count; i++) std::free(result->segments[i].text);
    std::free(result->segments);
    result->segments = nullptr;
    result->segment_count = 0;
}

void nodellm_stt_free(nodellm_stt* handle) {
    if (!handle) return;
    nodellm_stt_cancel(handle);
    { std::lock_guard<std::mutex> guard(handle->run); }  // wait for an in-flight transcription to observe the abort
    whisper_free(handle->context);
    delete handle;
}
const char* nodellm_stt_system_info(void) { return whisper_print_system_info(); }
}
