/* Text-to-speech engine over the sherpa-onnx C API (Supertonic family). Plain C, no JNI: the JNI layer (tts-jni.c) and the host
 * smoke driver call only these functions. One engine runs one synthesis at a time; cancel may be called from any thread. */
#ifndef NODELLM_TTS_ENGINE_H
#define NODELLM_TTS_ENGINE_H
#include <stddef.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef struct NodellmTts NodellmTts;

/* Return 0 to stop the synthesis. The samples are valid during the call only. */
typedef int (*NodellmTtsChunk)(const float *samples, int count, void *arg);

typedef struct NodellmTtsSupertonic {
  const char *duration_predictor, *text_encoder, *vector_estimator, *vocoder, *config, *unicode_indexer, *voice_style;
  int threads;
  /* Bit i set = logical CPU i may run the engine's threads (0 = no restriction). Applied to the loading thread, whose worker threads inherit it, and to every
   * synthesize call. Unusable masks (no online CPU in it) are ignored. */
  unsigned long long cpu_mask;
} NodellmTtsSupertonic;

/* NULL on failure; [error] then holds a message. */
NodellmTts *nodellm_speech_tts_create_supertonic(const NodellmTtsSupertonic *files, char *error, size_t error_size);
void nodellm_speech_tts_destroy(NodellmTts *tts);
int nodellm_speech_tts_sample_rate(const NodellmTts *tts);
int nodellm_speech_tts_speakers(const NodellmTts *tts);
/* Stops the running synthesis (or the next one to start until it begins). Safe from any thread. */
void nodellm_speech_tts_cancel(NodellmTts *tts);
/* 0 finished, 1 stopped (cancel or callback returned 0), -1 failed with a message in [error]. [language] is two or three lowercase letters. */
int nodellm_speech_tts_synthesize(NodellmTts *tts, const char *text, const char *language, int speaker, float speed, int steps,
                                  int max_chunk_chars, NodellmTtsChunk callback, void *arg, char *error, size_t error_size);

#ifdef __cplusplus
}
#endif
#endif
