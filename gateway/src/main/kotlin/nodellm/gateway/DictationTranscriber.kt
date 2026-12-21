package nodellm.gateway

import nodellm.core.Identity
import nodellm.core.QueueFull

/** One queued dictation transcription; [await] returns null when [timeoutMillis] passes first. */
interface DictationJob {
    fun await(timeoutMillis: Long): SpeechOutcome?
    fun cancel()
}

/**
 * The speech side of dictation: the active model and the node's speech queue. [unavailable] is the capability reason (null when an
 * active, loadable speech model exists). [submit] queues exactly one job and throws [IllegalStateException] with a message the
 * page may see when the job cannot be queued (no model, queue full, engine unavailable).
 */
interface DictationTranscriber {
    fun unavailable(): String?
    fun submit(audio: DecodedAudio, language: String?, session: String? = null): DictationJob
}

/**
 * Dictation over the node's global speech queue ([SpeechService.submit]) for [owner], the master, with the active speech model.
 * The language is the requested one, else the owner's preference; both apply only to a multilingual model, as for
 * microphone_transcribe ([QueuedMicrophoneTranscription]). With neither, the dictation [session] pins the language detected on its
 * first long utterance ([SessionLanguagePin]).
 */
class QueuedDictationTranscriber(
    private val speech: () -> SpeechService,
    private val models: () -> ActiveSpeechModel,
    private val owner: Identity,
    private val preferredLanguage: (Identity) -> String?,
    private val sessions: SpeechLanguageSessions = SpeechLanguageSessions(),
) : DictationTranscriber {
    override fun unavailable(): String? {
        val engine = speech().unavailable()
        if (engine == SpeechEngineHolder.STARTING) return engine // the library is still being read: not "no model" yet
        return if (models().current() == null) NO_SPEECH_MODEL else engine
    }

    override fun submit(audio: DecodedAudio, language: String?, session: String?): DictationJob {
        val model = models().current() ?: throw IllegalStateException(NO_SPEECH_MODEL)
        val service = speech()
        val choice = sessions.choose(owner.userId, session, language, model.multilingual) { preferredLanguage(owner) }
        val job = try {
            service.submit(owner, audio, choice.language)
        } catch (_: QueueFull) {
            throw IllegalStateException(QUEUE_FULL)
        }
        return object : DictationJob {
            override fun await(timeoutMillis: Long): SpeechOutcome? =
                job.await(timeoutMillis).also { if (it is SpeechOutcome.Done) choice.observe(it.transcription, audio.durationMs) }
            override fun cancel() = job.cancel()
        }
    }

    companion object {
        const val QUEUE_FULL = "The queue is full. Try again later."
        const val NO_SPEECH_MODEL = "No speech model is active. Install one in Models."
    }
}
