package nodellm.gateway

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import nodellm.core.Identity
import nodellm.core.QueueFull
import java.io.InputStream
import java.util.ArrayDeque
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ScheduledFuture

/**
 * `POST /api/voice/turn`: one utterance through the deterministic voice chain with streamed status events (SSE), and
 * `DELETE /api/voice/turn/{id}` to stop it. Multipart fields: `file` (WAV), optional `language`, optional `request`
 * (a JSON object with the conversation-run options `chat`, `project`, `tools`, `skills`, `model`, `parameters`, `previousRun`;
 * `messages` is refused because the transcript is the user message). Events, in order of occurrence:
 * `start`, `transcribing` (stage `stt`, state QUEUED or RUNNING), `transcript`, `answering` (stage `llm`, run id),
 * `answer`, `speak`, `done`; a stop is `failed` (stage, code, message) or `cancelled` (stage). Every stage is a job in the
 * node's global queue under the caller's identity, so master and client priorities apply at each enqueue.
 */
/** Result of starting a voice turn: running, or the HTTP-shaped refusal (status, code, message). */
sealed interface VoiceStart {
    class Started(val turn: VoiceTurn) : VoiceStart
    class Refused(val reply: Reply) : VoiceStart
}

class VoiceRoutes(private val speech: SpeechService?, private val conversations: ConversationEngine?,
                  private val startRun: (Identity, ByteArray) -> Reply,
                  /** The caller's saved speech language (or the phone's), used when the request names none. */
                  private val preferredLanguage: (Identity) -> String? = { null },
                  private val multilingual: () -> Boolean = { true },
                  /** Extra fields of the `speak` event while a voice model is active (see [TtsService.speakHint]). */
                  private val nodeVoice: () -> Map<String, Any?> = { emptyMap() },
                  private val sessions: SpeechLanguageSessions = SpeechLanguageSessions()) {
    private val active = ConcurrentHashMap<String, Pair<String, VoiceTurn>>()
    private val slots = VoiceTurnSlots(MAXIMUM_PER_USER)

    fun handle(identity: Identity, method: String, path: String, type: String?, body: ByteArray, allowStreaming: Boolean): Reply? {
        if (AudioPaths.isTurnCancel(method, path)) return cancel(identity, path.substringAfterLast('/'))
        if (path != AudioPaths.VOICE_TURN) return null
        if (method != "POST") return Reply.error(405, "METHOD_NOT_ALLOWED", "Method not supported.")
        if ("inference:submit" !in identity.scopes) return Reply.error(403, "SCOPE_REQUIRED", "Inference permission is missing.")
        if (!allowStreaming) return Reply.error(400, "STREAMING_REQUIRED", "The voice turn streams its events and needs an HTTP connection.")
        unavailable(identity)?.let { return it }
        val upload = try { AudioUpload.parse(type, body, "file", FIELDS) } catch (error: IllegalArgumentException) { return audioRefusal(error) }
        val options = try { options(upload.fields["request"]) } catch (error: IllegalArgumentException) { return Reply.error(400, "INVALID_VOICE_REQUEST", error.message ?: "Invalid request field.") }
        val language = try { AudioUpload.language(upload.fields["language"]); languageChoice(identity, upload.fields["language"], upload.fields["session"]) } catch (error: IllegalArgumentException) { return audioRefusal(error) }
        // The slot is taken before the turn exists, so concurrent requests cannot both pass the limit.
        if (!slots.tryAcquire(identity.userId)) return Reply.error(429, "VOICE_TURN_LIMIT", "Finish or cancel the running voice turn first.")
        val start = try { begin(identity, upload.audio, language, options) } catch (error: Throwable) { slots.release(identity.userId); throw error }
        return when (start) {
            is VoiceStart.Refused -> { slots.release(identity.userId); start.reply }
            is VoiceStart.Started -> Reply(200, "", VoiceTurnStream(start.turn) { active.remove(start.turn.id); slots.release(identity.userId) })
        }
    }

    /**
     * The same voice turn without HTTP, for the app's own hands-free loop: [audio] is the final utterance, [requestJson] the
     * optional run options (same rules as the `request` field). The caller pulls the turn's events itself and must call
     * [finished] when the turn ended (this removes it from the cancel registry). No per-user limit: the caller runs one live turn.
     */
    fun startInProcess(identity: Identity, audio: DecodedAudio, language: String?, requestJson: String?, session: String? = null): VoiceStart {
        unavailable(identity)?.let { return VoiceStart.Refused(it) }
        val options = try { options(requestJson) } catch (error: IllegalArgumentException) { return VoiceStart.Refused(Reply.error(400, "INVALID_VOICE_REQUEST", error.message ?: "Invalid request field.")) }
        return begin(identity, audio, languageChoice(identity, language, session), options)
    }

    /**
     * The language of one voice turn: an explicit tag, "auto" for detection, else the caller's preference ([SpeechLanguage.forModel],
     * the rule shared with transcription, microphone_transcribe and dictation). Without an explicit choice the engine never guesses
     * per utterance when a preference or the phone's language exists; when neither does, a [session] pins the language detected on
     * its first long utterance ([SessionLanguagePin]).
     */
    private fun languageChoice(identity: Identity, tag: String?, session: String?): LanguageChoice =
        sessions.choose(identity.userId, session, tag, multilingual()) { preferredLanguage(identity) }

    internal fun effectiveLanguage(identity: Identity, tag: String?, session: String? = null): String? = languageChoice(identity, tag, session).language

    fun finished(turn: VoiceTurn) { active.remove(turn.id) }

    private fun unavailable(identity: Identity): Reply? {
        if ("inference:submit" !in identity.scopes) return Reply.error(403, "SCOPE_REQUIRED", "Inference permission is missing.")
        val service = speech ?: return speechUnavailable("Speech-to-text is unavailable on this runtime.")
        if (conversations == null) return Reply.error(503, "CONVERSATIONS_UNAVAILABLE", "The orchestrator is unavailable on this runtime.")
        return service.unavailable()?.let { speechUnavailable(it, service.unavailableCode()) }
    }

    /** Queues the STT job and creates the turn; the LLM stage starts only after it. */
    private fun begin(identity: Identity, audio: DecodedAudio, choice: LanguageChoice, options: JsonObject): VoiceStart {
        val service = speech!!; val engine = conversations!!
        val job = try { service.submit(identity, audio, choice.language) }
            catch (_: QueueFull) { return VoiceStart.Refused(Reply.error(429, "QUEUE_FULL", "The queue is full. Try again later.")) }
            catch (_: IdentityRevoked) { return VoiceStart.Refused(identityRevoked()) }
            catch (error: IllegalStateException) { return VoiceStart.Refused(speechUnavailable(error.message ?: "Speech-to-text is unavailable.", service.unavailableCode())) }
        val id = UUID.randomUUID().toString()
        val turn = VoiceTurn(id, job) { transcript, language -> answerRun(identity, engine, options, transcript, language) }.also { it.nodeVoice = nodeVoice; it.transcribed = { transcription -> choice.observe(transcription, audio.durationMs) } }
        active[id] = identity.userId to turn
        return VoiceStart.Started(turn)
    }

    private fun cancel(identity: Identity, id: String): Reply {
        val turn = active[id]?.takeIf { it.first == identity.userId }?.second ?: return Reply.error(404, "NOT_FOUND", "Voice turn unavailable.")
        turn.cancel()
        return Reply.json(200, mapOf("cancelled" to true))
    }

    private fun options(text: String?): JsonObject {
        val data = if (text.isNullOrBlank()) JsonObject() else JsonInput.objectFrom(text.toByteArray(Charsets.UTF_8), MAXIMUM_OPTIONS_BYTES)
        require(!data.has("messages")) { "request must not contain messages: the transcript is the user message." }
        return data
    }

    /** Starts the conversation run through the same route (and permission checks) as a typed message. */
    private fun answerRun(identity: Identity, engine: ConversationEngine, options: JsonObject, transcript: String, language: String): VoiceAnswerRun {
        val request = options.deepCopy().apply {
            add("voice", JsonObject().apply { VoiceTurnNote.code(language)?.let { addProperty("language", it) } })
            add("messages", JsonArray().apply { add(JsonObject().apply { addProperty("role", "user"); addProperty("content", transcript) }) })
        }
        val reply = startAnswer(request) { startRun(identity, it) }
        if (reply.status != 202) {
            val error = runCatching { JsonParser.parseString(reply.body).asJsonObject }.getOrNull()
            throw VoiceStageRefused(error?.get("code")?.asString ?: "ANSWER_UNAVAILABLE", error?.get("message")?.asString ?: "The answer could not start.")
        }
        val runId = JsonParser.parseString(reply.body).asJsonObject.get("id").asString
        return object : VoiceAnswerRun {
            override val id = runId
            override fun cancel() { engine.cancel(identity, runId) }
            override fun poll(): VoiceAnswerState {
                val view = engine.result(identity, runId) ?: return VoiceAnswerState(true, false, error = "The run is no longer available.")
                // Live runs are maps, runs read back from the journal are JSON objects.
                fun field(name: String): String? = when (view) {
                    is Map<*, *> -> view[name]?.toString()
                    is JsonObject -> view.get(name)?.takeIf { it.isJsonPrimitive }?.asString
                    else -> null
                }
                val state = field("state")
                if (state !in ConversationRun.terminalStates) return engine.visibleSoFar(identity, runId).let { VoiceAnswerState(false, false, visible = it?.visible.orEmpty(), turn = it?.turn.orEmpty()) }
                val text = field("output").orEmpty()
                val error = field("error")
                return VoiceAnswerState(true, state == "COMPLETED", text, error, cancelled = state == "CANCELLED")
            }
        }
    }

    companion object {
        /**
         * Starts the run of a spoken turn. When the run it continues did not finish (it failed, or a barge-in stopped it) the node answers
         * 409 CONTINUATION_EXPIRED; the spoken question is then answered once without that history instead of ending the turn.
         */
        internal fun startAnswer(request: JsonObject, start: (ByteArray) -> Reply): Reply {
            val reply = start(request.toString().toByteArray(Charsets.UTF_8))
            if (reply.status != 409 || request.remove("previousRun") == null) return reply
            return start(request.toString().toByteArray(Charsets.UTF_8))
        }
        private val FIELDS = mapOf("language" to 16, "request" to 32_768, "session" to SpeechLanguageSessions.MAXIMUM_ID_LENGTH)
        private const val MAXIMUM_OPTIONS_BYTES = 32_768
        const val MAXIMUM_PER_USER = 2

    }
}

/** Per-user count of HTTP voice turns in flight. [tryAcquire] checks and counts in one step; every acquire is released once. */
class VoiceTurnSlots(private val limit: Int) {
    private val counts = HashMap<String, Int>()

    fun tryAcquire(userId: String): Boolean = synchronized(counts) {
        val running = counts[userId] ?: 0
        if (running >= limit) false else { counts[userId] = running + 1; true }
    }

    fun release(userId: String) {
        synchronized(counts) {
            val running = counts[userId] ?: return
            if (running <= 1) counts.remove(userId) else counts[userId] = running - 1
        }
    }
}

/**
 * Pull-based SSE of a [VoiceTurn]: no producer thread; the server's reads drive the chain. The turn is cancelled once
 * when the stream is closed early or no reader returns within [idleMillis] (client gone), and [onEnd] runs exactly once.
 */
class VoiceTurnStream(private val turn: VoiceTurn, idleMillis: Long = 30_000L, private val onEnd: () -> Unit = {}) : InputStream() {
    private val pending = ArrayDeque<ByteArray>()
    private var frame = byteArrayOf()
    private var cursor = 0
    @Volatile private var closed = false
    private var terminal = false
    private val gate = Any()
    private var readers = 0
    private var lastActivity = System.nanoTime()
    private val idleNanos = idleMillis * 1_000_000
    private val ended = java.util.concurrent.atomic.AtomicBoolean(false)
    private var lastFrame = System.nanoTime()
    private val watch: ScheduledFuture<*> = StreamWatch.every(maxOf(10L, idleMillis / 4)) { abandonIfIdle() }

    override fun read(): Int = guarded { if (ensureFrame()) frame[cursor++].toInt() and 255 else -1 }
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        require(offset >= 0 && length >= 0 && offset <= buffer.size - length)
        if (length == 0) return 0
        return guarded {
            if (!ensureFrame()) -1
            else minOf(length, frame.size - cursor).also { count -> frame.copyInto(buffer, offset, cursor, cursor + count); cursor += count }
        }
    }

    private fun ensureFrame(): Boolean {
        if (closed) return false
        if (cursor < frame.size) return true
        while (pending.isEmpty() && !terminal) advance()
        if (pending.isEmpty()) return false
        frame = pending.removeFirst(); cursor = 0
        return true
    }

    private fun advance() {
        val events = try { turn.pull(WAIT_MILLIS) } catch (_: RuntimeException) {
            turn.cancel(); terminal = true; finish()
            pending.add(sseEvent("failed", mapOf("stage" to "llm", "code" to "VOICE_TURN_FAILED", "message" to "The voice turn failed.")).toByteArray()); return
        }
        events.forEach { pending.add(sseEvent(it.name, it.data).toByteArray(Charsets.UTF_8)) }
        if (events.any { it.terminal } || turn.ended) { terminal = true; finish() }
        else if (events.isEmpty() && System.nanoTime() - lastFrame > KEEP_ALIVE_NANOS) pending.add(": keep-alive\n\n".toByteArray())
        if (pending.isNotEmpty()) lastFrame = System.nanoTime()
    }

    private fun finish() { watch.cancel(false); if (ended.compareAndSet(false, true)) onEnd() }

    private inline fun <T> guarded(action: () -> T): T {
        synchronized(gate) { readers++ }
        try { return action() } finally { synchronized(gate) { readers--; lastActivity = System.nanoTime() } }
    }

    private fun abandonIfIdle() {
        val abandoned = synchronized(gate) {
            if (closed || terminal || readers > 0 || System.nanoTime() - lastActivity < idleNanos) false
            else { closed = true; true }
        }
        if (abandoned) StreamWatch.async { stop() }
    }

    private fun stop() { if (!turn.ended) turn.cancel(); finish() }

    override fun close() { synchronized(gate) { closed = true }; stop() }

    companion object { private const val WAIT_MILLIS = 400L; private const val KEEP_ALIVE_NANOS = 10_000_000_000L }
}
