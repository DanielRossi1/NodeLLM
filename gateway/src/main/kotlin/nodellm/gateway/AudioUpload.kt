package nodellm.gateway

/** The audio routes and their request-size rule, shared with [RequestBodyLimits] so every HTTP adapter agrees. */
object AudioPaths {
    const val TRANSCRIPTIONS = "/v1/audio/transcriptions"
    /** `POST`, empty body: prepares the speech engine for a voice flow that is starting (docs/speech.md, "Warm-up"). */
    const val WARM = "/v1/audio/transcriptions/warm"
    const val SPEECH = "/v1/audio/speech"
    const val VOICE_TURN = "/api/voice/turn"
    private val voiceTurnCancel = Regex("/api/voice/turn/[0-9a-f-]{36}")

    /** A multipart upload: a binary body that must not be read as JSON. */
    fun isUpload(method: String, path: String) = method == "POST" && (path == TRANSCRIPTIONS || path == VOICE_TURN)
    fun isTurnCancel(method: String, path: String) = method == "DELETE" && voiceTurnCancel.matches(path)
}

/** A parsed audio request: the decoded utterance plus the text fields that came with it. */
class AudioUpload(val audio: DecodedAudio, val fields: Map<String, String>) {
    companion object {
        private val language = Regex("[a-z]{2,3}")

        /**
         * [files] names the one file field, [textFields] the allowed text fields with their byte limits; any other field is
         * refused so a client never believes an unsupported option took effect. Throws [AudioRejected] or IllegalArgumentException.
         */
        fun parse(type: String?, body: ByteArray, file: String, textFields: Map<String, Int>): AudioUpload {
            if (!MultipartForm.isMultipart(type)) throw MultipartRequired()
            val parts = MultipartForm.parse(type, body)
            val upload = parts.filter { it.name == file }
            require(upload.size == 1) { "Exactly one '$file' field with the audio is required." }
            val fields = HashMap<String, String>()
            for (part in parts) {
                if (part.name == file) continue
                val limit = textFields[part.name] ?: throw IllegalArgumentException("Unsupported field '${part.name}'. Supported fields: $file, ${textFields.keys.joinToString(", ")}.")
                require(part.filename == null && part.size <= limit) { "Field '${part.name}' must be text of at most $limit bytes." }
                require(part.name !in fields) { "Field '${part.name}' is repeated." }
                fields[part.name] = part.text()
            }
            val audio = upload.single().let { WavDecoder.decode(it.bytes, it.start, it.end) }
            return AudioUpload(audio, fields)
        }

        /** Language code or null for auto detection; anything else is a 400 before any job is queued. */
        fun language(value: String?): String? {
            val code = value?.trim()?.lowercase()?.takeIf { it.isNotEmpty() && it != "auto" } ?: return null
            require(language.matches(code)) { "language must be a two or three letter code such as \"it\", or \"auto\"." }
            if (!SpeechLanguage.accepts(code)) throw LanguageRejected()
            return code
        }
    }
}

/** The language is well formed but is not one the node supports ([SpeechLanguage.codes]); refused before any job is queued. */
class LanguageRejected : IllegalArgumentException(SpeechLanguage.UNSUPPORTED)

/** The request was not multipart/form-data. */
class MultipartRequired : IllegalArgumentException("multipart/form-data with a 'file' field is required.")

/**
 * The 503 of every audio route when speech-to-text cannot run. `code` stays `SPEECH_UNAVAILABLE` (the documented, stable API code);
 * `speechCode` adds why, as the capability codes `NO_MODEL`, `ENGINE_UNAVAILABLE` or `STARTING` (a cold start is transient, so a
 * client may retry), so a page can word the failure without parsing the message. [speechCode] is null only when it is not known.
 */
/** A key revoked, expired or suspended while its request was being queued. */
internal fun identityRevoked(): Reply = Reply.error(401, "IDENTITY_REVOKED", "Credential revoked.")

internal fun speechUnavailable(message: String, speechCode: String? = SpeechEngineHolder.CODE_ENGINE_UNAVAILABLE): Reply =
    Reply.json(503, mapOf("code" to "SPEECH_UNAVAILABLE", "message" to message, "speechCode" to speechCode,
        "error" to mapOf("code" to "SPEECH_UNAVAILABLE", "message" to message, "type" to "server_error")))

/** Maps an upload failure to the node's error reply; one place so both audio routes answer alike. */
internal fun audioRefusal(error: IllegalArgumentException): Reply = when (error) {
    is LanguageRejected -> Reply.error(400, "INVALID_LANGUAGE", error.message!!)
    is MultipartRequired -> Reply.error(415, "MULTIPART_REQUIRED", error.message!!)
    is AudioRejected -> if (error.unsupported) Reply.error(415, "UNSUPPORTED_AUDIO_FORMAT", error.message!!) else Reply.error(400, "INVALID_AUDIO", error.message!!)
    else -> Reply.error(400, "INVALID_AUDIO_REQUEST", error.message ?: "Invalid audio request.")
}
