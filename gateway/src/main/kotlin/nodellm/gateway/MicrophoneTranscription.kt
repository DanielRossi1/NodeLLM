package nodellm.gateway

import nodellm.core.Identity
import nodellm.core.QueueFull

/**
 * The speech part of microphone_transcribe: one capture, then one queued speech job. Platforms supply the implementation;
 * [UNIMPLEMENTED] answers that the device cannot provide it and [DENIED] refuses without reading anything (hosts without a phone).
 */
fun interface MicrophoneTranscription {
    fun transcribe(maxSeconds: Int, language: String?): Transcript

    companion object {
        val UNIMPLEMENTED = MicrophoneTranscription { _, _ -> throw ServiceUnavailable(NOT_IMPLEMENTED_ON_PLATFORM) }
        val DENIED = MicrophoneTranscription { _, _ -> throw ServicePermissionDenied() }
    }
}

/**
 * Records once through [microphone], then submits ONE job to the node's global speech queue ([SpeechService.submit], endpoint
 * `audio.transcriptions`) for [owner], the master. Order of checks: the active speech model first (nothing is recorded without
 * one), then the recording, then the job. The language is the explicit argument when given, else the owner's profile
 * preference; both apply only to a multilingual model, an English-only model always decodes English.
 */
class QueuedMicrophoneTranscription(
    private val microphone: MicrophoneSource,
    private val speech: () -> SpeechService,
    private val models: () -> ActiveSpeechModel,
    private val owner: Identity,
    private val preferredLanguage: (Identity) -> String?,
) : MicrophoneTranscription {
    override fun transcribe(maxSeconds: Int, language: String?): Transcript {
        val model = models().current() ?: throw ServiceUnavailable(if (speech().unavailable() == SpeechEngineHolder.STARTING) SpeechEngineHolder.STARTING else NO_SPEECH_MODEL)
        val service = speech()
        val requested = SpeechLanguage.forModel(language, model.multilingual) { preferredLanguage(owner) }
        val audio = MicrophoneBridge.recorded(microphone, maxSeconds, MicrophoneInput.CONVERSATION)
        val job = try {
            service.submit(owner, DecodedAudio(Pcm.toFloat(audio.samples), audio.sampleRate), requested)
        } catch (_: QueueFull) {
            throw ServiceUnavailable("The queue is full. Try again later.")
        } catch (error: IllegalStateException) {
            throw ServiceUnavailable(error.message ?: "Speech-to-text is unavailable.")
        }
        val outcome = job.await(WAIT_MILLIS) ?: run {
            job.cancel()
            throw ServiceUnavailable("The node did not finish the transcription in time. Try again.")
        }
        return when (outcome) {
            is SpeechOutcome.Done -> outcome.transcription.let {
                Transcript(it.text.trim(), it.language.ifEmpty { null }, it.durationMs / 1000.0)
            }
            is SpeechOutcome.Cancelled -> throw ServiceUnavailable("The transcription was cancelled.")
            is SpeechOutcome.Failed -> throw ServiceUnavailable(outcome.message)
        }
    }

    companion object {
        const val NO_SPEECH_MODEL = "No speech model is active. Install one in Models."
        /** A queued job waits behind a running chat generation; this bounds the tool call, the job is cancelled at the bound. */
        private const val WAIT_MILLIS = 180_000L
    }
}
