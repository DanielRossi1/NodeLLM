package nodellm.gateway

import nodellm.core.Identity
import nodellm.core.QueueFull

/**
 * `POST /v1/audio/transcriptions` in the shape of the common audio API: multipart `file`, `model`, `language`,
 * `response_format` (`json`, `text`, `verbose_json`). The work is one speech job in the node's global queue; the caller
 * waits for it. Same authentication, per-key budget, queue limits and error format as every other `/v1` route.
 * When the request omits `language` (or leaves it blank), the caller's own profile speech language applies; an explicit
 * `language` value, including `auto`, is used as sent. Other callers are never affected. The optional `session` field (an id the client
 * keeps for one dictation conversation) pins the language detected on its first long utterance when no language is set ([SessionLanguagePin]).
 */
class TranscriptionRoutes(private val speech: SpeechService?, private val preferredLanguage: (Identity) -> String? = { null },
                          private val multilingual: () -> Boolean = { true },
                          private val sessions: SpeechLanguageSessions = SpeechLanguageSessions(),
                          /** Blocking audio calls one key may hold at once; shared with speech synthesis so a key cannot take every HTTP worker. */
                          private val calls: ConcurrencyGate = ConcurrencyGate(AUDIO_CALLS_PER_KEY)) {
    fun handle(identity: Identity, method: String, path: String, type: String?, body: ByteArray): Reply? {
        if (path == AudioPaths.WARM) return warm(identity, method)
        if (path != AudioPaths.TRANSCRIPTIONS) return null
        if (method != "POST") return Reply.error(405, "METHOD_NOT_ALLOWED", "Method not supported.")
        if ("inference:submit" !in identity.scopes) return Reply.error(403, "SCOPE_REQUIRED", "The key cannot transcribe audio.")
        val service = speech ?: return speechUnavailable("Speech-to-text is unavailable on this runtime.")
        service.unavailable()?.let { return speechUnavailable(it, service.unavailableCode()) }
        val upload = try { AudioUpload.parse(type, body, "file", FIELDS) } catch (error: IllegalArgumentException) { return audioRefusal(error) }
        val format = upload.fields["response_format"]?.trim()?.lowercase() ?: "json"
        if (format !in FORMATS) return Reply.error(400, "UNSUPPORTED_RESPONSE_FORMAT", "response_format must be one of: ${FORMATS.joinToString(", ")}.")
        val model = upload.fields["model"]?.trim()
        if (model != null && model.isNotEmpty() && model != ALIAS && model != service.status()["model"]) return Reply.error(400, "MODEL_UNAVAILABLE", "Unknown speech model '$model'. Use '$ALIAS' or omit the field: the node has one speech model.")
        // The wire format is checked first (two or three letters, or auto, whatever the model); the language rule is SpeechLanguage.forModel,
        // shared with microphone_transcribe and dictation: an omitted or blank value uses the caller's profile, "auto" detects.
        val requested = upload.fields["language"]
        val choice = try {
            AudioUpload.language(requested)
            sessions.choose(identity.userId, upload.fields["session"], requested, multilingual()) { preferredLanguage(identity) }
        } catch (error: IllegalArgumentException) { return audioRefusal(error) }
        val held = identity.role != nodellm.core.Role.MASTER
        if (held && !calls.tryAcquire(identity.clientId)) return busy()
        try { return transcribe(identity, service, upload, choice, format) } finally { if (held) calls.release(identity.clientId) }
    }

    /**
     * `POST /v1/audio/transcriptions/warm`: a client that is about to record asks the node to have the speech engine ready. Same scope as
     * transcribing (a key that cannot transcribe cannot warm); the answer is 202 with `status` (`warming`, `ready`, `skipped`, `throttled`,
     * `unavailable`) and never waits for the load. The holder does the limiting: one warm-up at a time, one start per few seconds, nothing
     * while the node is busy.
     */
    private fun warm(identity: Identity, method: String): Reply {
        if (method != "POST") return Reply.error(405, "METHOD_NOT_ALLOWED", "Method not supported.")
        if ("inference:submit" !in identity.scopes) return Reply.error(403, "SCOPE_REQUIRED", "The key cannot transcribe audio.")
        val service = speech ?: return speechUnavailable("Speech-to-text is unavailable on this runtime.")
        service.unavailable()?.let { return speechUnavailable(it, service.unavailableCode()) }
        return Reply.json(202, mapOf("status" to service.warm().wire))
    }

    private fun transcribe(identity: Identity, service: SpeechService, upload: AudioUpload, choice: LanguageChoice, format: String): Reply {
        val job = try { service.submit(identity, upload.audio, choice.language) }
            catch (_: QueueFull) { return Reply.error(429, "QUEUE_FULL", "The queue is full. Try again later.") }
            catch (_: IdentityRevoked) { return identityRevoked() }
            catch (error: IllegalStateException) { return speechUnavailable(error.message ?: "Speech-to-text is unavailable.", service.unavailableCode()) }
        val outcome = when (val waited = ClientPresence.await(WAIT_MILLIS) { job.await(it) }) {
            is Wait.Ready -> waited.value
            Wait.TimedOut -> { job.cancel(); return Reply.error(503, "TRANSCRIPTION_TIMEOUT", "The node did not reach the transcription in time. Try again.") }
            Wait.ClientGone -> { job.cancel(); return clientGone() }
        }
        return when (outcome) {
            is SpeechOutcome.Done -> { choice.observe(outcome.transcription, upload.audio.durationMs); render(format, outcome.transcription) }
            is SpeechOutcome.Cancelled -> Reply.error(503, "TRANSCRIPTION_CANCELLED", "The transcription was cancelled.")
            is SpeechOutcome.Failed -> Reply.error(if (outcome.code == "INVALID_AUDIO") 400 else 503, outcome.code, outcome.message)
        }
    }

    private fun render(format: String, result: Transcription): Reply = when (format) {
        "text" -> Reply(200, result.text, headers = mapOf("Content-Type" to "text/plain; charset=utf-8"))
        "verbose_json" -> Reply.json(200, mapOf("task" to "transcribe", "language" to result.language, "duration" to result.durationMs / 1000.0, "text" to result.text, "segments" to emptyList<Any>()))
        else -> Reply.json(200, mapOf("text" to result.text))
    }

    private fun busy() = ConcurrencyGate.refusal("AUDIO_CONCURRENCY_LIMIT", "This key already has $AUDIO_CALLS_PER_KEY audio requests running. Wait for one to finish.")

    companion object {
        const val AUDIO_CALLS_PER_KEY = 2
        /** Clients of the audio transcription API send this model name; the node maps it to its one configured speech model. */
        const val ALIAS = "whisper-1"
        val FORMATS = listOf("json", "text", "verbose_json")
        private val FIELDS = mapOf("model" to 128, "language" to 16, "response_format" to 32, "session" to SpeechLanguageSessions.MAXIMUM_ID_LENGTH)
        private const val WAIT_MILLIS = 300_000L
    }
}
