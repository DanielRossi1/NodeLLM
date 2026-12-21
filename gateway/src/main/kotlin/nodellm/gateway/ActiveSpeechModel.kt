package nodellm.gateway

import nodellm.core.ModelRegistry
import nodellm.core.SpeechModelSelection

/**
 * The master's active speech-to-text model, read by the speech chain (the phase-3 transcription job). Only the master selects
 * it, in Models; reading it loads nothing and grants nothing. The chain passes [ActiveSpeechModelRef.path] to the speech runtime
 * and requests a language only when [ActiveSpeechModelRef.multilingual] is true.
 */
interface ActiveSpeechModel {
    /** The selected model with its installed weights, or null: nothing selected, the record is gone, or the file is missing. */
    fun current(): ActiveSpeechModelRef?
}

/** A selected speech model. [path] is the absolute path of the installed weights in the library folder. */
data class ActiveSpeechModelRef(val id: String, val path: String, val displayName: String, val multilingual: Boolean)

/** [ActiveSpeechModel] over the model library and the stored selection. [library] is read on each call, so a replaced registry is seen. */
class LibraryActiveSpeechModel(private val library: () -> ModelRegistry, private val selection: () -> SpeechModelSelection) : ActiveSpeechModel {
    override fun current(): ActiveSpeechModelRef? {
        val id = selection().activeId() ?: return null
        val registry = library()
        val record = registry.list().find { it.id == id && it.descriptor.isSpeechModel } ?: return null
        val file = registry.file(record.id)
        if (!file.isFile) return null
        return ActiveSpeechModelRef(record.id, file.absolutePath, record.displayName, record.descriptor.speech!!.multilingual)
    }
}
