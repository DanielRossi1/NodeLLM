/* JNI entry points of nodellm.gateway.SherpaRuntime over tts-engine. Strings are modified UTF-8 in JNI: voice file paths and the
 * language code are ASCII or plain BMP text, and the synthesised text is passed as UTF-16 and converted to UTF-8 here. */
#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

#include "tts-engine.h"

extern const char *nodellm_speech_runtime(void);

typedef struct Chunks {
  JNIEnv *env;
  jobject sink;
  jmethodID on_chunk;
  jfloatArray buffer;
  jsize capacity;
  int failed;
} Chunks;

static int deliver(const float *samples, int count, void *arg) {
  Chunks *chunks = (Chunks *)arg;
  JNIEnv *env = chunks->env;
  /* A fresh array per chunk: the Kotlin side keeps it (PcmSink contract), so it cannot be reused. */
  jfloatArray array = (*env)->NewFloatArray(env, count);
  if (!array) { chunks->failed = 1; return 0; }
  (*env)->SetFloatArrayRegion(env, array, 0, count, samples);
  jboolean keep_going = (*env)->CallBooleanMethod(env, chunks->sink, chunks->on_chunk, array);
  (*env)->DeleteLocalRef(env, array);
  if ((*env)->ExceptionCheck(env)) { chunks->failed = 1; return 0; }
  return keep_going == JNI_TRUE;
}

static void throw_state(JNIEnv *env, const char *message) {
  jclass type = (*env)->FindClass(env, "java/lang/IllegalStateException");
  if (type) (*env)->ThrowNew(env, type, message);
}

/* Copies a Java string as UTF-8 (the engine reads UTF-8); caller frees. NULL when out of memory. */
static char *utf8_of(JNIEnv *env, jstring value) {
  jsize units = (*env)->GetStringLength(env, value);
  const jchar *chars = (*env)->GetStringChars(env, value, NULL);
  if (!chars) return NULL;
  char *out = malloc((size_t)units * 3 + 1);
  if (out) {
    size_t at = 0;
    for (jsize i = 0; i < units; i++) {
      uint32_t c = chars[i];
      if (c >= 0xD800 && c < 0xDC00 && i + 1 < units && chars[i + 1] >= 0xDC00 && chars[i + 1] < 0xE000) {
        c = 0x10000 + ((c - 0xD800) << 10) + (chars[i + 1] - 0xDC00); i++;
      } else if (c >= 0xD800 && c < 0xE000) c = 0xFFFD;
      if (c < 0x80) out[at++] = (char)c;
      else if (c < 0x800) { out[at++] = (char)(0xC0 | (c >> 6)); out[at++] = (char)(0x80 | (c & 0x3F)); }
      else if (c < 0x10000) { out[at++] = (char)(0xE0 | (c >> 12)); out[at++] = (char)(0x80 | ((c >> 6) & 0x3F)); out[at++] = (char)(0x80 | (c & 0x3F)); }
      else { out[at++] = (char)(0xF0 | (c >> 18)); out[at++] = (char)(0x80 | ((c >> 12) & 0x3F)); out[at++] = (char)(0x80 | ((c >> 6) & 0x3F)); out[at++] = (char)(0x80 | (c & 0x3F)); }
    }
    out[at] = 0;
  }
  (*env)->ReleaseStringChars(env, value, chars);
  return out;
}

JNIEXPORT jlong JNICALL Java_nodellm_gateway_SherpaRuntime_nativeCreateSupertonic(JNIEnv *env, jobject self, jstring duration, jstring encoder,
    jstring estimator, jstring vocoder, jstring config, jstring indexer, jstring style, jint threads, jlong cpu_mask) {
  (void)self;
  jstring in[7] = {duration, encoder, estimator, vocoder, config, indexer, style};
  char *paths[7] = {0};
  jlong result = 0;
  int ok = 1;
  for (int i = 0; i < 7; i++) { paths[i] = in[i] ? utf8_of(env, in[i]) : NULL; if (!paths[i]) ok = 0; }
  if (ok) {
    NodellmTtsSupertonic files = {paths[0], paths[1], paths[2], paths[3], paths[4], paths[5], paths[6], threads, (unsigned long long)cpu_mask};
    char error[160] = {0};
    NodellmTts *tts = nodellm_speech_tts_create_supertonic(&files, error, sizeof error);
    if (tts) result = (jlong)(intptr_t)tts; else throw_state(env, error[0] ? error : "the voice model could not be loaded");
  } else throw_state(env, "a voice file path is missing");
  for (int i = 0; i < 7; i++) free(paths[i]);
  return result;
}

JNIEXPORT void JNICALL Java_nodellm_gateway_SherpaRuntime_nativeFree(JNIEnv *env, jobject self, jlong handle) {
  (void)env; (void)self;
  nodellm_speech_tts_destroy((NodellmTts *)(intptr_t)handle);
}

JNIEXPORT void JNICALL Java_nodellm_gateway_SherpaRuntime_nativeCancel(JNIEnv *env, jobject self, jlong handle) {
  (void)env; (void)self;
  nodellm_speech_tts_cancel((NodellmTts *)(intptr_t)handle);
}

JNIEXPORT jint JNICALL Java_nodellm_gateway_SherpaRuntime_nativeSampleRate(JNIEnv *env, jobject self, jlong handle) {
  (void)env; (void)self;
  return nodellm_speech_tts_sample_rate((NodellmTts *)(intptr_t)handle);
}

JNIEXPORT jint JNICALL Java_nodellm_gateway_SherpaRuntime_nativeSpeakers(JNIEnv *env, jobject self, jlong handle) {
  (void)env; (void)self;
  return nodellm_speech_tts_speakers((NodellmTts *)(intptr_t)handle);
}

JNIEXPORT jstring JNICALL Java_nodellm_gateway_SherpaRuntime_nativeRuntimeInfo(JNIEnv *env, jobject self) {
  (void)self;
  return (*env)->NewStringUTF(env, nodellm_speech_runtime());
}

JNIEXPORT jint JNICALL Java_nodellm_gateway_SherpaRuntime_nativeSynthesize(JNIEnv *env, jobject self, jlong handle, jstring text, jstring language,
    jint speaker, jfloat speed, jint steps, jint max_chunk_chars, jobject sink) {
  (void)self;
  jclass sink_class = (*env)->GetObjectClass(env, sink);
  jmethodID on_chunk = sink_class ? (*env)->GetMethodID(env, sink_class, "onChunk", "([F)Z") : NULL;
  if (!on_chunk) { throw_state(env, "the audio sink is unusable"); return -1; }
  char *utf8 = text ? utf8_of(env, text) : NULL;
  char *code = language ? utf8_of(env, language) : NULL;
  if (!utf8 || !code) { free(utf8); free(code); throw_state(env, "out of memory"); return -1; }
  Chunks chunks = {env, sink, on_chunk, NULL, 0, 0};
  char error[160] = {0};
  int status = nodellm_speech_tts_synthesize((NodellmTts *)(intptr_t)handle, utf8, code, speaker, speed, steps, max_chunk_chars, deliver, &chunks, error, sizeof error);
  free(utf8); free(code);
  if ((*env)->ExceptionCheck(env)) return -1;
  if (chunks.failed) { throw_state(env, "the audio sink failed"); return -1; }
  if (status < 0) { throw_state(env, error[0] ? error : "speech synthesis failed"); return -1; }
  return status;
}
