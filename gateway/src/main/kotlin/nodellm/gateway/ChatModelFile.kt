package nodellm.gateway

import nodellm.core.ModelDescriptor

/** A library file that has no chat settings (a speech model): presets, KV cache and automatic limits do not apply to it. */
class ModelNotConfigurable(message: String) : IllegalArgumentException(message)

/** Guards the chat settings paths (presets, memory, KV formats, automatic limits): a descriptor that is not a chat model is refused. */
object ChatModelFile {
    const val SPEECH_MESSAGE = "This is a speech model; it has no presets/KV settings."

    /** [descriptor] of a language model file, returned as is; a speech model (.bin) is refused with [SPEECH_MESSAGE]. */
    fun checked(descriptor: ModelDescriptor): ModelDescriptor {
        if (descriptor.isSpeechModel) throw ModelNotConfigurable(SPEECH_MESSAGE)
        return descriptor
    }
}
