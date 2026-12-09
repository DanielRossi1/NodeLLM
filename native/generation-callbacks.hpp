#pragma once
// The Kotlin TokenSink of one request: cancel poll, streamed text and the "context ready" signal. Created on the request thread.
#include <jni.h>
#include <cstddef>
#include <stdexcept>

class GenerationCallbacks {
public:
    GenerationCallbacks(JNIEnv *env, jobject callback) : env_(env), callback_(callback), type_(env->GetObjectClass(callback)) {
        cancelled_ = env->GetMethodID(type_, "isCancelled", "()Z");
        chunk_ = env->GetMethodID(type_, "onChunk", "([B)V");
        ready_ = env->GetMethodID(type_, "onContextReady", "()V");
        if (!cancelled_ || !chunk_ || !ready_) {
            env->ExceptionClear(); // NoSuchMethodError must not stay pending: the caller reports a plain failure
            env->DeleteLocalRef(type_);
            throw std::runtime_error("Generation callback methods missing");
        }
    }
    ~GenerationCallbacks() { env_->DeleteLocalRef(type_); }
    GenerationCallbacks(const GenerationCallbacks &) = delete;
    GenerationCallbacks &operator=(const GenerationCallbacks &) = delete;

    /** False when the Java side threw. */
    bool ready() const { env_->CallVoidMethod(callback_, ready_); return !env_->ExceptionCheck(); }
    bool cancelled() const { return env_->CallBooleanMethod(callback_, cancelled_) || env_->ExceptionCheck(); }
    bool emit(const char *data, size_t size) const {
        auto output = env_->NewByteArray(static_cast<jsize>(size));
        if (!output) return false;
        env_->SetByteArrayRegion(output, 0, static_cast<jsize>(size), reinterpret_cast<const jbyte *>(data));
        env_->CallVoidMethod(callback_, chunk_, output);
        env_->DeleteLocalRef(output);
        return !env_->ExceptionCheck();
    }

private:
    JNIEnv *env_;
    jobject callback_;
    jclass type_;
    jmethodID cancelled_, chunk_, ready_;
};
