package nodellm.gateway

import nodellm.core.JobState

/** One status event of a voice turn, as sent to the client. */
data class VoiceEvent(val name: String, val data: Map<String, Any?> = emptyMap()) {
    val terminal: Boolean get() = name == "done" || name == "failed" || name == "cancelled"
}

/** The answer stage refused to start (queue full, denied, unavailable); the turn ends at stage `llm` with this code. */
class VoiceStageRefused(val code: String, message: String) : RuntimeException(message)

/** A started LLM run of one voice turn. */
interface VoiceAnswerRun {
    val id: String
    fun poll(): VoiceAnswerState
    fun cancel()
}

/** [terminal] with [completed] true carries the final [text]; otherwise [error] says why the run ended. */
data class VoiceAnswerState(val terminal: Boolean, val completed: Boolean, val text: String = "", val error: String? = null, val cancelled: Boolean = false,
                            /** While the run is not terminal: the visible prose written so far (no reasoning, no tool-call markup), cumulative; empty when unknown. */
                            val visible: String = "",
                            /** Names the model turn [visible] belongs to; empty between two turns. A new name means a new turn whose text is unrelated to the previous one. */
                            val turn: String = "")

/** Starts the model run for a transcript. Called exactly once per turn, only after the STT job succeeded, as the turn's identity. */
fun interface VoiceAnswerStage { fun start(transcript: String, language: String): VoiceAnswerRun }

/**
 * One utterance through the voice chain, strictly sequential and deterministic (docs/speech.md): the STT job is already
 * queued when the turn is created; the LLM run is started only after that job succeeded with a non-empty transcript; the
 * answer is announced for speaking only after the LLM run completed. A failure or cancel at any stage ends the turn with an
 * event that names the stage (`stt` or `llm`) and no later stage is started. Speech may start before the answer is complete (the owner's
 * instruction of 18 Dec 2026): while the run writes, every completed sentence of its visible text is announced as a `sentence` event
 * ([SpokenSentenceStream]), in order, never reasoning or tool-call markup; the client speaks each one as it arrives. Each model turn of the run has its own
 * cutter (a tool step or a correction starts a turn whose text is unrelated to the previous one). When the run completes, the final answer is cut with the same
 * rules and compared with the sentences announced: the part not announced yet follows as `sentence` events (all of it when the final text extends what was
 * spoken; only the sentences not already spoken when the final answer differs from a draft that was read), and the final `speak` event carries `streamed: true`
 * whenever any sentence was announced. `streamed: true` is final for the client: it only finishes its stream and never reads the whole `text` again (that text
 * is for display, it may repeat what was spoken). An answer that was never announced as sentences arrives whole in `speak` with `streamed: false`.
 *
 * Pull-based: [pull] advances the chain and returns the events produced, waiting at most [pull]'s limit for progress.
 */
class VoiceTurn(val id: String, private val transcription: SpeechJob, private val answering: VoiceAnswerStage) {
    /** Called once with the finished transcription, before the answer stage starts (the session language pin learns from it). */
    var transcribed: (Transcription) -> Unit = {}
    /** Extra `speak` fields when the node has an active voice model ([TtsService.speakHint]); empty means the client uses its own voices. */
    @Volatile var nodeVoice: () -> Map<String, Any?> = { emptyMap() }

    private enum class Phase { NEW, STT, LLM, ENDED }
    @Volatile private var phase = Phase.NEW
    private var answer: VoiceAnswerRun? = null
    private var language = ""
    private var lastState: JobState? = null
    /** The cutter of the model turn being written (named by [turnName]) and the sentences announced for it; [announced] has those of every turn, in order. */
    private var sentences: SpokenSentenceStream? = null
    private var turnName = ""
    private val turnSentences = ArrayList<String>()
    private val announced = ArrayList<String>()
    private var sentenceCount = 0
    @Volatile private var stopped = false

    val ended: Boolean @Synchronized get() = phase == Phase.ENDED

    /** Stops the chain at its current stage; a later [pull] reports `cancelled` naming that stage. Safe from any thread. */
    fun cancel() {
        stopped = true
        transcription.cancel()
        val run = synchronized(this) { answer }
        run?.cancel()
    }

    fun pull(waitMillis: Long): List<VoiceEvent> {
        synchronized(this) {
            if (phase == Phase.ENDED) return emptyList()
            if (phase == Phase.NEW) {
                phase = Phase.STT
                return listOf(VoiceEvent("start", mapOf("id" to id)), transcribing())
            }
        }
        return if (phase == Phase.STT) transcribe(waitMillis) else answer(waitMillis)
    }

    private fun transcribing() = VoiceEvent("transcribing", mapOf("stage" to "stt", "state" to (transcription.state()?.name ?: "QUEUED")))

    private fun end(vararg events: VoiceEvent): List<VoiceEvent> { synchronized(this) { phase = Phase.ENDED }; return events.toList() }
    private fun cancelled(stage: String) = end(VoiceEvent("cancelled", mapOf("stage" to stage)))
    private fun failed(stage: String, code: String, message: String) = end(VoiceEvent("failed", mapOf("stage" to stage, "code" to code, "message" to message)))

    private fun transcribe(waitMillis: Long): List<VoiceEvent> {
        val outcome = transcription.await(waitMillis)
        if (outcome == null) {
            if (stopped) return cancelled("stt")
            val state = transcription.state()
            if (state == lastState) return emptyList()
            lastState = state
            return listOf(transcribing())
        }
        return when (outcome) {
            is SpeechOutcome.Cancelled -> cancelled("stt")
            is SpeechOutcome.Failed -> failed("stt", outcome.code, outcome.message)
            is SpeechOutcome.Done -> {
                if (stopped) return cancelled("stt")
                val text = outcome.transcription.text.trim()
                if (text.isEmpty()) return failed("stt", "NO_SPEECH", "No speech was recognised in the recording.")
                language = outcome.transcription.language
                transcribed(outcome.transcription)
                val transcript = VoiceEvent("transcript", mapOf("text" to text, "language" to language,
                    "durationMs" to outcome.transcription.durationMs, "processingMs" to outcome.transcription.processingMs))
                // The LLM stage is enqueued here and nowhere else: after STT succeeded, never before, never speculatively.
                val run = try { answering.start(text, language) } catch (error: VoiceStageRefused) { return listOf(transcript) + failed("llm", error.code, error.message ?: "The answer could not start.") }
                    catch (error: RuntimeException) { return listOf(transcript) + failed("llm", "ANSWER_UNAVAILABLE", "The answer could not start.") }
                synchronized(this) { answer = run; phase = Phase.LLM }
                if (stopped) run.cancel()
                listOf(transcript, VoiceEvent("answering", mapOf("stage" to "llm", "run" to run.id)))
            }
        }
    }

    private fun answer(waitMillis: Long): List<VoiceEvent> {
        val run = synchronized(this) { answer!! }
        val state = run.poll()
        if (!state.terminal) {
            if (stopped) return cancelled("llm")
            val spoken = sentenceEvents(streamed(state))
            if (spoken.isNotEmpty()) return spoken
            try { Thread.sleep(minOf(waitMillis, POLL_MILLIS)) } catch (_: InterruptedException) { Thread.currentThread().interrupt(); run.cancel(); return cancelled("llm") }
            return emptyList()
        }
        if (stopped || state.cancelled) return cancelled("llm")
        if (!state.completed) return failed("llm", "ANSWER_FAILED", state.error ?: "The answer was interrupted.")
        if (state.text.isBlank()) return failed("llm", "EMPTY_ANSWER", "The model returned no answer.")
        // With an active voice model the event says `audio: "node"`; the client then requests the synthesis itself as its own queue job under its own identity
        // and priority (never enqueued here). An answer that arrived whole (no sentence was announced while it was written) is spoken from the `speak` event;
        // one that was streamed gets what it still lacks as sentences, and `speak` only ends the stream.
        val rest = if (sentenceCount > 0) sentenceEvents(remainder(state.text)) else emptyList()
        return end(*(rest + listOf(VoiceEvent("answer", mapOf("text" to state.text, "run" to run.id)),
            VoiceEvent("speak", mapOf("text" to state.text, "language" to language, "streamed" to (sentenceCount > 0)) + nodeVoice()),
            VoiceEvent("done", mapOf("id" to id)))).toTypedArray())
    }

    /** The sentences completed by the text of the turn being written; a new turn starts a new cutter, and no text (between two turns, withheld while correcting) changes nothing. */
    private fun streamed(state: VoiceAnswerState): List<String> {
        if (state.visible.isEmpty()) return emptyList()
        if (state.turn != turnName || sentences == null) { turnName = state.turn; sentences = SpokenSentenceStream(language.takeIf { it.isNotBlank() }); turnSentences.clear() }
        return sentences!!.update(state.visible).also { turnSentences += it; announced += it }
    }

    /**
     * What the final answer still has to say after the sentences already announced: the answer is cut with the cutter's rules and compared with the sentences of
     * the last turn (or of all turns, for a run continued after the output limit). When the final text extends them, the rest follows. When it does not (the
     * model rewrote what was read: a corrected or replaced draft), the sentences that were not announced already follow; a sentence that was read is never read twice.
     */
    private fun remainder(finalText: String): List<String> {
        val full = SpokenSentenceStream(language.takeIf { it.isNotBlank() }).finish(finalText)
        for (spoken in listOf(announced, turnSentences)) if (spoken.isNotEmpty() && full.size >= spoken.size && full.subList(0, spoken.size) == spoken) return full.drop(spoken.size)
        val heard = announced.toSet()
        return full.filter { it !in heard }
    }

    private fun sentenceEvents(texts: List<String>): List<VoiceEvent> = texts.map { VoiceEvent("sentence", mapOf("text" to it, "index" to sentenceCount++, "language" to language) + nodeVoice()) }

    companion object { const val POLL_MILLIS = 150L }
}
