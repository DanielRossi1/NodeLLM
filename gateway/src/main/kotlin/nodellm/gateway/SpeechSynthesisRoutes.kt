package nodellm.gateway

import com.google.gson.JsonObject
import nodellm.core.Identity
import nodellm.core.QueueFull
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicInteger

/**
 * `POST /v1/audio/speech` in the shape of the common audio API: JSON `model`, `input`, `voice`, `response_format` (`wav` or `pcm`),
 * `speed`, plus `language` and `normalize` (default false: the input is read as written; true strips markdown and writes numbers, dates, units and so on as words, see [SpokenText]). The work is one synthesis job in the node's global queue; the caller waits and gets the whole audio.
 * Same authentication, per-key budget, queue limits and error format as every other `/v1` route. Every reply that carries audio
 * says so with `X-Synthetic-Audio: true` (the voice model's license asks for the disclosure).
 * An omitted `voice` is the master's selected voice; a voice is a name of the package (F1 to M5) or its number; an omitted `language`
 * is the caller's profile speech language when the voice speaks it, else the package default.
 */
class SpeechSynthesisRoutes(private val tts: TtsService?, private val preferredLanguage: (Identity) -> String? = { null },
                            /** Shared with transcription: blocking audio calls one key may hold at once. */
                            private val calls: ConcurrencyGate = ConcurrencyGate(TranscriptionRoutes.AUDIO_CALLS_PER_KEY)) {
    fun handle(identity: Identity, method: String, path: String, body: ByteArray): Reply? {
        if (path != AudioPaths.SPEECH) return null
        if (method != "POST") return Reply.error(405, "METHOD_NOT_ALLOWED", "Method not supported.")
        if ("inference:submit" !in identity.scopes) return Reply.error(403, "SCOPE_REQUIRED", "The key cannot synthesise speech.")
        val service = tts ?: return Reply.error(503, "TTS_UNAVAILABLE", "Text-to-speech is unavailable on this runtime.")
        service.unavailable()?.let { return Reply.error(503, "TTS_UNAVAILABLE", it) }
        val fields = try { parse(body) } catch (error: IllegalArgumentException) { return Reply.error(400, "INVALID_REQUEST", error.message ?: "Invalid request.") }
        if (fields.format !in FORMATS) return Reply.error(400, "UNSUPPORTED_RESPONSE_FORMAT", "response_format must be one of: ${FORMATS.joinToString(", ")}.")
        val status = service.status()
        fields.model?.let { model ->
            if (model != status["model"] && model !in ALIASES) return Reply.error(400, "MODEL_UNAVAILABLE", "Unknown voice model '$model'. Omit the field or use '${ALIASES.first()}': the node has one voice model.")
        }
        val plan = try {
            val voice = fields.voice?.let { resolveVoice(status, it) }
            val language = fields.language ?: preferredLanguage(identity)?.takeIf { it in languages(status) }
            val spoken = if (fields.normalize) SpokenText.plain(fields.input, language ?: status["defaultLanguage"] as? String).also { require(it.isNotBlank()) { "The input has nothing to read aloud." } } else fields.input
            service.plan(SynthesisRequest(spoken, voice, fields.speed, language))
        } catch (error: IllegalArgumentException) { return Reply.error(400, "INVALID_REQUEST", error.message ?: "Invalid request.") }
          catch (error: IllegalStateException) { return Reply.error(503, "TTS_UNAVAILABLE", error.message ?: "Text-to-speech is unavailable.") }
        val held = identity.role != nodellm.core.Role.MASTER
        if (held && !calls.tryAcquire(identity.clientId)) return ConcurrencyGate.refusal("AUDIO_CONCURRENCY_LIMIT",
            "This key already has ${TranscriptionRoutes.AUDIO_CALLS_PER_KEY} audio requests running. Wait for one to finish.")
        try { return synthesize(identity, service, plan, fields.format) } finally { if (held) calls.release(identity.clientId) }
    }

    private fun synthesize(identity: Identity, service: TtsService, plan: SynthesisPlan, format: String): Reply {
        val pcm = ByteArrayOutputStream()
        val rate = AtomicInteger(0)
        val job = try { service.submit(identity, plan, { pcm.reset() }) { samples, sampleRate -> rate.set(sampleRate); WavEncoder.pcm16(samples, pcm); true } }
            catch (_: QueueFull) { return Reply.error(429, "QUEUE_FULL", "The queue is full. Try again later.") }
            catch (_: IdentityRevoked) { return identityRevoked() }
            catch (error: IllegalStateException) { return Reply.error(503, "TTS_UNAVAILABLE", error.message ?: "Text-to-speech is unavailable.") }
        val outcome = when (val waited = ClientPresence.await(WAIT_MILLIS) { job.await(it) }) {
            is Wait.Ready -> waited.value
            Wait.TimedOut -> { job.cancel(); return Reply.error(503, "SYNTHESIS_TIMEOUT", "The node did not reach the speech job in time. Try again.") }
            Wait.ClientGone -> { job.cancel(); return clientGone() }
        }
        return when (outcome) {
            is SynthesisOutcome.Done -> audio(format, rate.get(), pcm.toByteArray(), outcome.result)
            is SynthesisOutcome.Cancelled -> Reply.error(503, "SYNTHESIS_CANCELLED", "The speech job was cancelled.")
            is SynthesisOutcome.Failed -> Reply.error(if (outcome.code == "INVALID_TEXT") 400 else 503, outcome.code, outcome.message)
        }
    }

    private fun audio(format: String, sampleRate: Int, pcm: ByteArray, result: TtsResult): Reply {
        val common = mapOf("X-Synthetic-Audio" to "true", "X-Sample-Rate" to sampleRate.toString(), "X-Audio-Duration-Ms" to result.audioMillis.toString())
        return if (format == "pcm") Reply(200, "", headers = common + ("Content-Type" to "audio/pcm"), bytes = pcm)
        else Reply(200, "", headers = common + ("Content-Type" to "audio/wav"), bytes = WavEncoder.wav(sampleRate, pcm))
    }

    @Suppress("UNCHECKED_CAST")
    private fun languages(status: Map<String, Any?>): List<String> = status["languages"] as? List<String> ?: emptyList()

    /** A voice by package name (case-insensitive) or number; anything else is refused with the names that exist. */
    @Suppress("UNCHECKED_CAST")
    private fun resolveVoice(status: Map<String, Any?>, voice: String): Int? {
        if (voice.equals("default", true) || voice.equals("auto", true)) return null
        val voices = status["voices"] as? List<Map<String, Any?>> ?: emptyList()
        voices.firstOrNull { (it["name"] as String).equals(voice, true) }?.let { return it["id"] as Int }
        voice.toIntOrNull()?.let { number -> if (voices.any { it["id"] == number }) return number }
        throw IllegalArgumentException("Unknown voice '$voice'. Use one of: ${voices.joinToString(", ") { it["name"] as String }}.")
    }

    private class Fields(val model: String?, val input: String, val voice: String?, val format: String, val speed: Float?, val language: String?, val normalize: Boolean)

    private fun parse(body: ByteArray): Fields {
        val json: JsonObject = JsonInput.objectFrom(body)
        require(json.keySet().all { it in KNOWN }) { "Unexpected fields: ${json.keySet().filter { it !in KNOWN }.joinToString(", ")}." }
        fun text(name: String, maximum: Int): String? = json.get(name)?.takeUnless { it.isJsonNull }?.let {
            require(it.isJsonPrimitive && it.asJsonPrimitive.isString) { "$name must be a string." }
            it.asString.also { value -> require(value.length <= maximum) { "$name is too long." } }
        }
        val input = text("input", TtsLimits.MAX_CHARS) ?: throw IllegalArgumentException("input is required.")
        val speed = json.get("speed")?.takeUnless { it.isJsonNull }?.let {
            require(it.isJsonPrimitive && it.asJsonPrimitive.isNumber) { "speed must be a number." }
            it.asFloat.also { value -> require(value.isFinite()) { "speed must be a finite number." } }
        }
        val voice = json.get("voice")?.takeUnless { it.isJsonNull }?.let {
            require(it.isJsonPrimitive && (it.asJsonPrimitive.isString || it.asJsonPrimitive.isNumber)) { "voice must be a string or a number." }
            it.asString.also { value -> require(value.length <= 32) { "voice is too long." } }
        }
        val normalize = json.get("normalize")?.takeUnless { it.isJsonNull }?.let {
            require(it.isJsonPrimitive && it.asJsonPrimitive.isBoolean) { "normalize must be true or false." }
            it.asBoolean
        } ?: false
        return Fields(text("model", 128)?.trim()?.takeIf { it.isNotEmpty() }, input, voice?.trim()?.takeIf { it.isNotEmpty() },
            text("response_format", 32)?.trim()?.lowercase() ?: "wav", speed, text("language", 16)?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }, normalize)
    }

    companion object {
        /** Clients of the audio speech API send these model names; the node maps them to its one voice model. */
        val ALIASES = listOf("tts-1", "tts-1-hd")
        val FORMATS = listOf("wav", "pcm")
        private val KNOWN = setOf("model", "input", "voice", "response_format", "speed", "language", "normalize")
        private const val WAIT_MILLIS = 300_000L
    }
}
