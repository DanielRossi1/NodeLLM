package nodellm.core

/** Message counts shared by the HTTP input, the prompt builder and the native JNI reader. */
object PromptMessageLimit {
    /** Conversation messages accepted from a client or from the chat history. */
    const val HISTORY = 64
    /** The native prompt also carries the system message and the reply to a pending question. */
    const val RESERVED = 2
    /** Largest count accepted by native/jni-messages.hpp (kMaxPromptMessages must equal this). */
    const val NATIVE = HISTORY + RESERVED
}
