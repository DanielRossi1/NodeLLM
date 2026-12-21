/* Host smoke for libnodellm-speech: one operation per process so peak RSS (ru_maxrss) is attributable.
 *   speech-smoke asr <models/parakeet> <wav16k-mono>
 *   speech-smoke vad <silero_vad.onnx> <wav16k-mono>
 *   speech-smoke supertonic <models/supertonic3> <out.wav> <lang> <sid> <text>
 *   speech-smoke pocket <vocab.json> <token_scores.json> <flow> <main> <enc> <dec> <textcond> <ref.wav> <out.wav> <text>
 * Uses only the exported C API. Spike code, not product code. */
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <sys/resource.h>
#include "sherpa-onnx/c-api/c-api.h"

static double now(void) { struct timespec t; clock_gettime(CLOCK_MONOTONIC, &t); return t.tv_sec + t.tv_nsec * 1e-9; }
static void rss(const char *tag) { struct rusage r; getrusage(RUSAGE_SELF, &r); printf("%s peak_rss_mb=%.0f\n", tag, r.ru_maxrss / 1024.0); }
static char *path(const char *dir, const char *name) { char *p = malloc(strlen(dir) + strlen(name) + 2); sprintf(p, "%s/%s", dir, name); return p; }

static double g_t0, g_first = -1;
static int32_t on_chunk(const float *s, int32_t n, float p, void *arg) {
  (void)s; (void)arg;
  if (g_first < 0) { g_first = now() - g_t0; printf("first_chunk_s=%.3f samples=%d progress=%.2f\n", g_first, n, p); }
  return 1;
}

static int asr(const char *dir, const char *wav) {
  const SherpaOnnxWave *w = SherpaOnnxReadWave(wav);
  if (!w) { fprintf(stderr, "bad wav\n"); return 1; }
  SherpaOnnxOfflineRecognizerConfig c; memset(&c, 0, sizeof c);
  c.decoding_method = "greedy_search";
  c.model_config.num_threads = 4; c.model_config.provider = "cpu";
  c.model_config.tokens = path(dir, "tokens.txt");
  c.model_config.transducer.encoder = path(dir, "encoder.int8.onnx");
  c.model_config.transducer.decoder = path(dir, "decoder.int8.onnx");
  c.model_config.transducer.joiner = path(dir, "joiner.int8.onnx");
  double t0 = now();
  const SherpaOnnxOfflineRecognizer *r = SherpaOnnxCreateOfflineRecognizer(&c);
  if (!r) { fprintf(stderr, "recognizer failed\n"); return 1; }
  printf("load_s=%.2f\n", now() - t0); rss("after_load");
  const SherpaOnnxOfflineStream *s = SherpaOnnxCreateOfflineStream(r);
  t0 = now();
  SherpaOnnxAcceptWaveformOffline(s, w->sample_rate, w->samples, w->num_samples);
  SherpaOnnxDecodeOfflineStream(r, s);
  double dt = now() - t0, dur = (double)w->num_samples / w->sample_rate;
  const SherpaOnnxOfflineRecognizerResult *res = SherpaOnnxGetOfflineStreamResult(s);
  printf("text: %s\nlang=%s audio_s=%.2f decode_s=%.2f rtf=%.3f\n", res->text, res->lang ? res->lang : "", dur, dt, dt / dur);
  rss("after_decode");
  return 0;
}

static int vad(const char *model, const char *wav) {
  const SherpaOnnxWave *w = SherpaOnnxReadWave(wav);
  SherpaOnnxVadModelConfig c; memset(&c, 0, sizeof c);
  c.silero_vad.model = model; c.silero_vad.threshold = 0.5f; c.silero_vad.min_silence_duration = 0.5f;
  c.silero_vad.min_speech_duration = 0.25f; c.silero_vad.window_size = 512; c.silero_vad.max_speech_duration = 30;
  c.sample_rate = 16000; c.num_threads = 1; c.provider = "cpu";
  const SherpaOnnxVoiceActivityDetector *v = SherpaOnnxCreateVoiceActivityDetector(&c, 30.0f);
  if (!v) { fprintf(stderr, "vad failed\n"); return 1; }
  double t0 = now();
  for (int32_t i = 0; i + 512 <= w->num_samples; i += 512) SherpaOnnxVoiceActivityDetectorAcceptWaveform(v, w->samples + i, 512);
  SherpaOnnxVoiceActivityDetectorFlush(v);
  int n = 0;
  while (!SherpaOnnxVoiceActivityDetectorEmpty(v)) {
    const SherpaOnnxSpeechSegment *s = SherpaOnnxVoiceActivityDetectorFront(v);
    printf("segment %d: start=%.2fs dur=%.2fs\n", n++, s->start / 16000.0, s->n / 16000.0);
    SherpaOnnxDestroySpeechSegment(s); SherpaOnnxVoiceActivityDetectorPop(v);
  }
  double dt = now() - t0, dur = (double)w->num_samples / 16000;
  printf("segments=%d audio_s=%.2f vad_s=%.3f rtf=%.4f\n", n, dur, dt, dt / dur); rss("after_vad");
  return 0;
}

static int finish(const SherpaOnnxOfflineTts *t, const char *text, SherpaOnnxGenerationConfig *g, const char *out) {
  g_t0 = now();
  const SherpaOnnxGeneratedAudio *a = SherpaOnnxOfflineTtsGenerateWithConfig(t, text, g, on_chunk, NULL);
  double dt = now() - g_t0;
  if (!a) { fprintf(stderr, "generate failed\n"); return 1; }
  double dur = (double)a->n / a->sample_rate;
  printf("audio_s=%.2f sr=%d gen_s=%.2f rtf=%.3f first_chunk_s=%.3f\n", dur, a->sample_rate, dt, dt / dur, g_first);
  SherpaOnnxWriteWave(a->samples, a->n, a->sample_rate, out); rss("after_gen");
  SherpaOnnxDestroyOfflineTtsGeneratedAudio(a);
  return 0;
}

int main(int argc, char **argv) {
  if (argc < 4) return 2;
  printf("runtime=%s\n", "nodellm-speech");
  if (!strcmp(argv[1], "asr")) return asr(argv[2], argv[3]);
  if (!strcmp(argv[1], "vad")) return vad(argv[2], argv[3]);
  SherpaOnnxOfflineTtsConfig c; memset(&c, 0, sizeof c);
  c.model.num_threads = 4; c.model.debug = 0;
  SherpaOnnxGenerationConfig g; memset(&g, 0, sizeof g);
  double t0 = now();
  if (!strcmp(argv[1], "supertonic") && argc >= 7) {
    const char *d = argv[2];
    c.model.supertonic.duration_predictor = path(d, "duration_predictor.int8.onnx");
    c.model.supertonic.text_encoder = path(d, "text_encoder.int8.onnx");
    c.model.supertonic.vector_estimator = path(d, "vector_estimator.int8.onnx");
    c.model.supertonic.vocoder = path(d, "vocoder.int8.onnx");
    c.model.supertonic.tts_json = path(d, "tts.json");
    c.model.supertonic.unicode_indexer = path(d, "unicode_indexer.bin");
    c.model.supertonic.voice_style = path(d, "voice.bin");
    char extra[64]; snprintf(extra, sizeof extra, "{\"lang\": \"%s\"}", argv[4]);
    g.sid = atoi(argv[5]); g.num_steps = 8; g.speed = 1.0f; g.extra = extra;
    const SherpaOnnxOfflineTts *t = SherpaOnnxCreateOfflineTts(&c);
    if (!t) return 1;
    printf("load_s=%.2f\n", now() - t0); rss("after_load");
    return finish(t, argv[6], &g, argv[3]);
  }
  if (!strcmp(argv[1], "pocket") && argc >= 12) {
    c.model.pocket.vocab_json = argv[2]; c.model.pocket.token_scores_json = argv[3];
    c.model.pocket.lm_flow = argv[4]; c.model.pocket.lm_main = argv[5];
    c.model.pocket.encoder = argv[6]; c.model.pocket.decoder = argv[7]; c.model.pocket.text_conditioner = argv[8];
    c.model.pocket.voice_embedding_cache_capacity = 4;
    const SherpaOnnxWave *w = SherpaOnnxReadWave(argv[9]);
    if (!w) return 1;
    g.reference_audio = w->samples; g.reference_audio_len = w->num_samples; g.reference_sample_rate = w->sample_rate;
    g.extra = "{\"max_reference_audio_len\": 10.0, \"seed\": 42}";
    const SherpaOnnxOfflineTts *t = SherpaOnnxCreateOfflineTts(&c);
    if (!t) return 1;
    printf("load_s=%.2f\n", now() - t0); rss("after_load");
    return finish(t, argv[11], &g, argv[10]);
  }
  return 2;
}
