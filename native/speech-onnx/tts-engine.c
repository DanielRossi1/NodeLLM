#define _GNU_SOURCE
#include "tts-engine.h"

#include <sched.h>

#include <stdatomic.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "sherpa-onnx/c-api/c-api.h"

struct NodellmTts {
  const SherpaOnnxOfflineTts *engine;
  atomic_int cancel;
  unsigned long long cpu_mask;
};

typedef struct Relay {
  NodellmTts *tts;
  NodellmTtsChunk callback;
  void *arg;
  int stopped;
} Relay;


/* Restricts the calling thread to the CPUs of [mask] and remembers its old set; [unpin] restores it. A zero mask, an unusable one or a
 * failing call leaves the thread untouched. */
typedef struct Pin { cpu_set_t previous; int active; } Pin;

static Pin pin_to(unsigned long long mask) {
  Pin pin; memset(&pin, 0, sizeof pin);
  if (!mask) return pin;
  cpu_set_t wanted; CPU_ZERO(&wanted);
  for (int cpu = 0; cpu < 64 && cpu < CPU_SETSIZE; cpu++) if (mask >> cpu & 1ULL) CPU_SET(cpu, &wanted);
  if (sched_getaffinity(0, sizeof pin.previous, &pin.previous) != 0) return pin;
  CPU_AND(&wanted, &wanted, &pin.previous);
  if (CPU_COUNT(&wanted) == 0) return pin;
  pin.active = sched_setaffinity(0, sizeof wanted, &wanted) == 0;
  return pin;
}

static void unpin(const Pin *pin) { if (pin->active) sched_setaffinity(0, sizeof pin->previous, &pin->previous); }

static void fail(char *error, size_t size, const char *message) {
  if (error && size) snprintf(error, size, "%s", message);
}

NodellmTts *nodellm_speech_tts_create_supertonic(const NodellmTtsSupertonic *files, char *error, size_t error_size) {
  if (!files || !files->duration_predictor || !files->text_encoder || !files->vector_estimator || !files->vocoder || !files->config ||
      !files->unicode_indexer || !files->voice_style) { fail(error, error_size, "a voice file path is missing"); return NULL; }
  SherpaOnnxOfflineTtsConfig config;
  memset(&config, 0, sizeof config);
  config.model.supertonic.duration_predictor = files->duration_predictor;
  config.model.supertonic.text_encoder = files->text_encoder;
  config.model.supertonic.vector_estimator = files->vector_estimator;
  config.model.supertonic.vocoder = files->vocoder;
  config.model.supertonic.tts_json = files->config;
  config.model.supertonic.unicode_indexer = files->unicode_indexer;
  config.model.supertonic.voice_style = files->voice_style;
  config.model.num_threads = files->threads > 0 ? files->threads : 1;
  config.model.provider = "cpu";
  NodellmTts *tts = calloc(1, sizeof *tts);
  if (!tts) { fail(error, error_size, "out of memory"); return NULL; }
  tts->cpu_mask = files->cpu_mask;
  Pin pin = pin_to(files->cpu_mask);
  tts->engine = SherpaOnnxCreateOfflineTts(&config);
  unpin(&pin);
  if (!tts->engine) { free(tts); fail(error, error_size, "the voice model could not be loaded"); return NULL; }
  atomic_init(&tts->cancel, 0);
  return tts;
}

void nodellm_speech_tts_destroy(NodellmTts *tts) {
  if (!tts) return;
  SherpaOnnxDestroyOfflineTts(tts->engine);
  free(tts);
}

int nodellm_speech_tts_sample_rate(const NodellmTts *tts) { return tts ? SherpaOnnxOfflineTtsSampleRate(tts->engine) : 0; }
int nodellm_speech_tts_speakers(const NodellmTts *tts) { return tts ? SherpaOnnxOfflineTtsNumSpeakers(tts->engine) : 0; }
void nodellm_speech_tts_cancel(NodellmTts *tts) { if (tts) atomic_store(&tts->cancel, 1); }

static int32_t relay(const float *samples, int32_t count, float progress, void *arg) {
  (void)progress;
  Relay *relay_state = (Relay *)arg;
  if (atomic_load(&relay_state->tts->cancel)) { relay_state->stopped = 1; return 0; }
  if (!relay_state->callback(samples, count, relay_state->arg)) { relay_state->stopped = 1; return 0; }
  return 1;
}

static int language_ok(const char *language) {
  size_t length = language ? strlen(language) : 0;
  if (length < 2 || length > 3) return 0;
  for (size_t i = 0; i < length; i++) if (language[i] < 'a' || language[i] > 'z') return 0;
  return 1;
}

int nodellm_speech_tts_synthesize(NodellmTts *tts, const char *text, const char *language, int speaker, float speed, int steps,
                                  int max_chunk_chars, NodellmTtsChunk callback, void *arg, char *error, size_t error_size) {
  if (!tts || !text || !callback || !language_ok(language) || speaker < 0 || steps < 1 || max_chunk_chars < 1 || !(speed > 0.0f)) {
    fail(error, error_size, "invalid synthesis arguments"); return -1;
  }
  /* A cancel that came while idle belongs to a finished call: the caller checks its own stop flag before starting. */
  atomic_store(&tts->cancel, 0);
  char extra[96];
  snprintf(extra, sizeof extra, "{\"lang\": \"%s\", \"max_len\": %d}", language, max_chunk_chars);
  SherpaOnnxGenerationConfig generation;
  memset(&generation, 0, sizeof generation);
  generation.sid = speaker;
  generation.speed = speed;
  generation.num_steps = steps;
  generation.extra = extra;
  Relay state = {tts, callback, arg, 0};
  Pin pin = pin_to(tts->cpu_mask);
  const SherpaOnnxGeneratedAudio *audio = SherpaOnnxOfflineTtsGenerateWithConfig(tts->engine, text, &generation, relay, &state);
  unpin(&pin);
  int cancelled = atomic_exchange(&tts->cancel, 0);
  int produced = audio ? audio->n : 0;
  if (audio) SherpaOnnxDestroyOfflineTtsGeneratedAudio(audio);
  if (state.stopped || cancelled) return 1;
  if (produced <= 0) { fail(error, error_size, "the engine produced no audio"); return -1; }
  return 0;
}
