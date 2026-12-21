// Narrow C API over whisper.cpp for NodeLLM speech-to-text. CPU only. One handle serializes its own transcriptions;
// cancel() may be called from any thread. Input is 16 kHz mono float PCM in [-1, 1].
#ifndef NODELLM_STT_H
#define NODELLM_STT_H
#include <stddef.h>
#include <stdint.h>
#ifdef __cplusplus
extern "C" {
#endif

typedef struct nodellm_stt nodellm_stt;

// One decoded whisper segment, in order. Released with the result.
typedef struct {
    char* text;             // UTF-8 as whisper produced it (leading space kept)
    float no_speech_prob;   // whisper's no-speech probability for this segment, 0..1
} nodellm_stt_segment;

typedef struct {
    char language[16];      // ISO code whisper decoded in ("en"), or empty when unknown
    int64_t audio_ms;       // input duration
    int64_t processing_ms;  // wall time inside whisper_full (VAD included)
    int audio_ctx;          // encoder window used, in 20 ms positions (1500 = full)
    nodellm_stt_segment* segments;
    size_t segment_count;
} nodellm_stt_result;

// Decoding and VAD settings, applied once to a freshly loaded handle (before its first transcription).
typedef struct {
    int beam_size;              // <= 1: greedy (whisper's temperature fallback stays on); >= 2: beam search
    const char* vad_model_path; // NULL or "": VAD off. Otherwise the whisper.cpp Silero VAD model (ggml)
    float vad_threshold;        // speech probability threshold
    int vad_min_speech_ms;      // shortest speech segment kept
    int vad_min_silence_ms;     // silence that ends a speech segment
    int vad_speech_pad_ms;      // padding kept around each speech segment
    float vad_max_speech_s;     // longest speech segment before a forced split (keep below whisper's 30 s window)
    // Short-clip fast path (docs/speech.md, "Short utterances"). dynamic_audio_ctx 0 keeps whisper's full 1500-position window
    // and its default decoding for every clip. 1 sizes the encoder window to the clip (ceil(seconds * 50) + audio_ctx_margin,
    // at least audio_ctx_min, at most 1500) for clips up to short_clip_max_s, and for those clips also decodes without
    // timestamps as one segment with no temperature fallback. Longer clips always take the full path.
    int dynamic_audio_ctx;
    int audio_ctx_margin;       // extra 20 ms positions after the clip
    int audio_ctx_min;          // floor of the window, in positions
    float short_clip_max_s;     // longest clip that takes the fast path
    int short_clip_fallback;    // 1: fast-path clips keep whisper's temperature fallback (re-decode on repetition or low confidence)
    int fixed_audio_ctx;        // > 0: always this window (1..1500), overrides the dynamic rule; evaluation runs only
} nodellm_stt_options;

enum { NODELLM_STT_SAMPLE_RATE = 16000 };

// Returns NULL and fills error (NUL-terminated, truncated to error_size) on failure. threads <= 0 selects a default.
nodellm_stt* nodellm_stt_load(const char* model_path, int threads, char* error, size_t error_size);
// Returns 0 on success, -1 with a message when the options are invalid, the VAD model cannot be read, or the handle has
// already transcribed (options are fixed after the first transcription).
int nodellm_stt_configure(nodellm_stt* handle, const nodellm_stt_options* options, char* error, size_t error_size);
// language: NULL, "" or "auto" detect; otherwise a whisper language code. translate: 1 = translate to English.
// threads <= 0 keeps the load-time value. Returns 0 on success, 1 when cancelled, -1 on error.
int nodellm_stt_transcribe(nodellm_stt* handle, const float* pcm, size_t samples, const char* language, int translate,
                           int threads, nodellm_stt_result* result, char* error, size_t error_size);
// Exercises the loaded model on a second of synthetic audio (VAD context, encoder, decoder, buffers, worker threads) so the first real
// transcription does not pay for them. Takes the handle's run slot like a transcription and is cancelled by nodellm_stt_cancel; the output
// is discarded. Returns 0 on success, 1 when cancelled, -1 on error.
int nodellm_stt_warm(nodellm_stt* handle, int threads, char* error, size_t error_size);
// Asks the running (or next-starting) transcription of this handle to stop; the flag is cleared when a transcription starts.
void nodellm_stt_cancel(nodellm_stt* handle);
void nodellm_stt_result_free(nodellm_stt_result* result);
void nodellm_stt_free(nodellm_stt* handle);
// Library identity (whisper system info string), static storage.
const char* nodellm_stt_system_info(void);

#ifdef __cplusplus
}
#endif
#endif
