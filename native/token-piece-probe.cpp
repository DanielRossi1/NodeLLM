#include "engine.hpp"
#include "token-piece.hpp"
#include "jni-guard.hpp"

// Diagnostic only, no HTTP route, no model/KV/sampling mutation.
extern "C" JNIEXPORT jobjectArray JNICALL
Java_nodellm_android_NativeBackend_nativeTokenPieces(JNIEnv *env,jobject,jlong handle,jbyteArray text) {
    try {
        if (!handle) throw std::runtime_error("Model missing");
        const auto input = bytes(env,text);
        if (input.empty() || input.size()>8192) throw std::runtime_error("Probe input exceeds limit");
        const auto *vocab = llama_model_get_vocab(reinterpret_cast<Engine *>(handle)->model.get());
        const int count = -llama_tokenize(vocab,input.data(),input.size(),nullptr,0,false,true);
        if (count<1 || count>8192) throw std::runtime_error("Probe token count invalid");
        std::vector<llama_token> tokens(count);
        if (llama_tokenize(vocab,input.data(),input.size(),tokens.data(),count,false,true)!=count)
            throw std::runtime_error("Probe tokenization failed");
        auto result = env->NewObjectArray(2,env->FindClass("[B"),nullptr);
        if (!result) return nullptr;
        for (int mode=0;mode<2;mode++) {
            std::string output; TokenPiece piece(vocab);
            for (auto token : tokens) {
                if (llama_vocab_is_eog(vocab,token)) continue;
                piece.decode(token,mode!=0); output.append(piece.data(),piece.size());
            }
            auto row = env->NewByteArray(output.size());
            if (!row) return nullptr;
            env->SetByteArrayRegion(row,0,output.size(),reinterpret_cast<const jbyte *>(output.data()));
            env->SetObjectArrayElement(result,mode,row); env->DeleteLocalRef(row);
        }
        return result;
    } JNI_CATCH(env, nullptr)
}
