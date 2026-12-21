package nodellm.gateway

/** Whether the Silero VAD model is available to whisper.cpp (docs/speech.md, "Quality levers"). */
sealed interface SpeechVadState {
    /** [path] is the file whisper reads. It is internal and never sent to clients. */
    data class Ready(val path: String) : SpeechVadState

    /** VAD is off. [reason] is written for the master's Status and never contains a private path. */
    data class Missing(val reason: String) : SpeechVadState
}

/**
 * The VAD model of one platform. [probe] is cheap and only reports availability for Status. [resolve] makes the file ready
 * and verified; the engine factory calls it inside a queued job, once per engine load.
 */
interface SpeechVadSource {
    fun probe(): SpeechVadState
    fun resolve(): SpeechVadState
}

/** The pinned model as the build recorded it: file name, size and SHA-256 (`silero-vad.properties`, written by tools/fetch-stt-vad.py). */
data class SpeechVadPin(val file: String, val size: Long, val sha256: String) {
    companion object {
        /** Name of the pin file that sits next to the model in the build output. */
        const val PROPERTIES = "silero-vad.properties"
        private val SHA256 = Regex("[0-9a-f]{64}")
        private val FILE = Regex("[A-Za-z0-9._-]{1,128}")

        /** The pin, or null when the text lacks a valid file name, size or SHA-256. */
        fun parse(text: String): SpeechVadPin? {
            val values = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") && '=' in it }
                .associate { line -> line.substringBefore('=').trim() to line.substringAfter('=').trim() }
            val file = values["file"]?.takeIf { FILE.matches(it) } ?: return null
            val size = values["size"]?.toLongOrNull()?.takeIf { it > 0 } ?: return null
            val sha = values["sha256"]?.takeIf { SHA256.matches(it) } ?: return null
            return SpeechVadPin(file, size, sha)
        }
    }
}

/** Decoding for one engine: VAD on when [source] resolves to a file, off otherwise (the engine still works). */
fun speechDecodingFor(source: SpeechVadSource): SpeechDecoding =
    SpeechDecoding(vadModelPath = (source.resolve() as? SpeechVadState.Ready)?.path)

/** The engine factory for [SpeechEngineHolder]: every load resolves the VAD file on the queued job's thread. */
fun whisperSpeechFactory(source: SpeechVadSource, threads: () -> Int = { SpeechThreads.cap() }): (String) -> SpeechToText = { path ->
    WhisperSpeechToText(maximumThreads = threads(), decoding = speechDecodingFor(source)).also { it.load(path) }
}
