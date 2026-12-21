// JNI bridge for nodellm.gateway.WhisperRuntime (libnodellm-stt, own whisper.cpp + ggml; see native/stt/CMakeLists.txt).
#include <jni.h>
#include <cstring>
#include <string>
#include <vector>
#include "stt.h"

namespace {
std::string utf8(JNIEnv* env, jstring value) {
    if (!value) return "";
    const char* chars = env->GetStringUTFChars(value, nullptr);
    std::string out = chars ? chars : "";
    if (chars) env->ReleaseStringUTFChars(value, chars);
    return out;
}
void throwNew(JNIEnv* env, const char* type, const std::string& message) {
    jclass cls = env->FindClass(type);
    if (cls) env->ThrowNew(cls, message.c_str());
}
// Stores one field and drops its local reference, so a long segment list does not fill the local reference table.
void setField(JNIEnv* env, jobjectArray array, jsize index, jobject value) {
    env->SetObjectArrayElement(array, index, value);
    if (value) env->DeleteLocalRef(value);
}
// Whisper text is UTF-8 that may split a code point at a segment edge or hold 4-byte sequences (emoji), which NewStringUTF
// cannot take (it expects modified UTF-8). The bytes go out unchanged; the Kotlin side decodes them.
jbyteArray newUtf8Bytes(JNIEnv* env, const char* text) {
    const jsize length = static_cast<jsize>(std::strlen(text));
    jbyteArray array = env->NewByteArray(length);
    if (array && length > 0) env->SetByteArrayRegion(array, 0, length, reinterpret_cast<const jbyte*>(text));
    return array;
}
}

extern "C" {
JNIEXPORT jlong JNICALL Java_nodellm_gateway_WhisperRuntime_nativeLoad(JNIEnv* env, jobject, jstring path, jint threads) {
    char error[256] = {0};
    nodellm_stt* handle = nodellm_stt_load(utf8(env, path).c_str(), threads, error, sizeof(error));
    if (!handle) { throwNew(env, "java/lang/IllegalStateException", error); return 0; }
    return reinterpret_cast<jlong>(handle);
}
// Applies decoding and VAD settings to a freshly loaded handle. An empty vadModelPath turns VAD off.
JNIEXPORT void JNICALL Java_nodellm_gateway_WhisperRuntime_nativeConfigure(JNIEnv* env, jobject, jlong handle, jint beamSize,
        jstring vadModelPath, jfloat vadThreshold, jint vadMinSpeechMs, jint vadMinSilenceMs, jint vadSpeechPadMs, jfloat vadMaxSpeechS,
        jboolean dynamicAudioCtx, jint audioCtxMargin, jint audioCtxMin, jfloat shortClipMaxS, jboolean shortClipFallback, jint fixedAudioCtx) {
    const std::string vad = utf8(env, vadModelPath);
    nodellm_stt_options options{};
    options.beam_size = beamSize;
    options.vad_model_path = vad.c_str();
    options.vad_threshold = vadThreshold;
    options.vad_min_speech_ms = vadMinSpeechMs;
    options.vad_min_silence_ms = vadMinSilenceMs;
    options.vad_speech_pad_ms = vadSpeechPadMs;
    options.vad_max_speech_s = vadMaxSpeechS;
    options.dynamic_audio_ctx = dynamicAudioCtx ? 1 : 0;
    options.audio_ctx_margin = audioCtxMargin;
    options.audio_ctx_min = audioCtxMin;
    options.short_clip_max_s = shortClipMaxS;
    options.short_clip_fallback = shortClipFallback ? 1 : 0;
    options.fixed_audio_ctx = fixedAudioCtx;
    char error[256] = {0};
    if (nodellm_stt_configure(reinterpret_cast<nodellm_stt*>(handle), &options, error, sizeof(error)) != 0) {
        throwNew(env, "java/lang/IllegalStateException", error);
    }
}
JNIEXPORT void JNICALL Java_nodellm_gateway_WhisperRuntime_nativeFree(JNIEnv*, jobject, jlong handle) {
    nodellm_stt_free(reinterpret_cast<nodellm_stt*>(handle));
}
// True when the warm-up ran to the end, false when it was cancelled. Errors throw IllegalStateException.
JNIEXPORT jboolean JNICALL Java_nodellm_gateway_WhisperRuntime_nativeWarm(JNIEnv* env, jobject, jlong handle, jint threads) {
    char error[256] = {0};
    const int status = nodellm_stt_warm(reinterpret_cast<nodellm_stt*>(handle), threads, error, sizeof(error));
    if (status < 0) { throwNew(env, "java/lang/IllegalStateException", error); return JNI_FALSE; }
    return status == 0 ? JNI_TRUE : JNI_FALSE;
}
JNIEXPORT void JNICALL Java_nodellm_gateway_WhisperRuntime_nativeCancel(JNIEnv*, jobject, jlong handle) {
    nodellm_stt_cancel(reinterpret_cast<nodellm_stt*>(handle));
}
JNIEXPORT jstring JNICALL Java_nodellm_gateway_WhisperRuntime_nativeSystemInfo(JNIEnv* env, jobject) {
    return env->NewStringUTF(nodellm_stt_system_info());
}
// Returns [language, audioMs, processingMs, segmentCount, audioCtx, then per segment: no-speech probability in millionths (an integer,
// so the text does not depend on the process locale) as String, text as byte[] (UTF-8, undecoded)]; null when cancelled.
// Errors throw IllegalStateException. Segment text is raw whisper output; the Kotlin side decodes and filters it.
JNIEXPORT jobjectArray JNICALL Java_nodellm_gateway_WhisperRuntime_nativeTranscribe(
        JNIEnv* env, jobject, jlong handle, jfloatArray pcm, jstring language, jboolean translate, jint threads) {
    const jsize count = pcm ? env->GetArrayLength(pcm) : 0;
    std::vector<float> samples(static_cast<size_t>(count));
    if (count > 0) env->GetFloatArrayRegion(pcm, 0, count, samples.data());
    const std::string lang = utf8(env, language);
    nodellm_stt_result result;
    char error[256] = {0};
    const int status = nodellm_stt_transcribe(reinterpret_cast<nodellm_stt*>(handle), samples.data(), samples.size(),
                                               lang.c_str(), translate ? 1 : 0, threads, &result, error, sizeof(error));
    if (status == 1) return nullptr;
    if (status != 0) { throwNew(env, "java/lang/IllegalStateException", error); return nullptr; }
    jclass objectClass = env->FindClass("java/lang/Object");
    const jsize fields = 5 + static_cast<jsize>(result.segment_count) * 2;
    jobjectArray out = env->NewObjectArray(fields, objectClass, nullptr);
    if (out) {
        setField(env, out, 0, env->NewStringUTF(result.language));
        setField(env, out, 1, env->NewStringUTF(std::to_string(result.audio_ms).c_str()));
        setField(env, out, 2, env->NewStringUTF(std::to_string(result.processing_ms).c_str()));
        setField(env, out, 3, env->NewStringUTF(std::to_string(result.segment_count).c_str()));
        setField(env, out, 4, env->NewStringUTF(std::to_string(result.audio_ctx).c_str()));
        for (size_t i = 0; i < result.segment_count; i++) {
            const auto& segment = result.segments[i];
            const jsize at = 5 + static_cast<jsize>(i) * 2;
            setField(env, out, at, env->NewStringUTF(std::to_string(static_cast<long long>(segment.no_speech_prob * 1000000.0f + 0.5f)).c_str()));
            setField(env, out, at + 1, newUtf8Bytes(env, segment.text ? segment.text : ""));
        }
    }
    nodellm_stt_result_free(&result);
    return out;
}
}
