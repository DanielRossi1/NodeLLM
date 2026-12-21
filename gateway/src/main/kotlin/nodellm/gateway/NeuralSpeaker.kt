package nodellm.gateway

import nodellm.core.Identity
import java.util.concurrent.Executors

/**
 * Plays synthesised audio. One player serves one spoken answer: [write] queues samples (blocking only while the device buffer is full)
 * and returns false once [stop] was called; [finish] blocks until everything written was played; [close] releases the device.
 */
interface PcmPlayer {
    fun write(samples: FloatArray, sampleRate: Int): Boolean
    /** Blocks until the queued audio was played, or until [stop]. */
    fun finish()
    /** Drops queued audio at once (barge-in). Safe from any thread, idempotent. */
    fun stop()
    fun close()
    /** Actionable text when the device could not play (the answer was not heard), null while healthy. */
    val failure: String? get() = null
}

/**
 * Hands-free voice with the app's own voice model (docs/tts-plan.md): the answer is read sentence by sentence ([SpeechChunks]: whole sentences, very short ones
 * merged, only an overlong one cut at a clause end) and each chunk is one synthesis job in the node's global queue ([TtsService.submit], as [identity], the master;
 * the audio lane, so it runs beside a generation). [stream] reads an answer while the model still writes it: each completed sentence is queued as it arrives.
 * [speak] is the same for a text that is already complete. The audio goes through a [BufferedPlayer]: a chunk is submitted as soon as the previous one was
 * synthesised, while the audio before it still plays (one chunk of look-ahead), so speech continues without gaps whenever synthesis is faster than playback.
 * [stop] cancels the running job, drops the queued sentences and the audio; [done] is not called after it.
 */
class NeuralSpeaker(private val tts: TtsService, private val identity: Identity, private val player: () -> PcmPlayer,
                    private val waitMillis: Long = 300_000L) : Speaker {
    private val worker = Executors.newCachedThreadPool { task -> Thread(task, "nodellm-voice-speak").apply { isDaemon = true } }
    private var generation = 0L
    private var current: Run? = null

    /** The sentences of one answer, in order; [END] after the last one. */
    private class Run(val id: Long, val player: PcmPlayer) : SpeechStream {
        @Volatile var stopped = false; @Volatile var job: SynthesisJob? = null
        val sentences = java.util.concurrent.LinkedBlockingQueue<String>()
        override fun add(sentence: String) { if (!stopped) sentences.add(sentence) }
        override fun finish() { sentences.add(END) }
    }

    override val unavailableReason: String? get() = tts.unavailable()?.let { if (tts.status()["code"] == TtsEngineHolder.CODE_STARTING) null else Speaker.NO_VOICE }

    override fun speak(text: String, language: String?, done: (problem: String?) -> Unit): Boolean {
        val run = open(language, done) ?: return false
        SpeechChunks.plan(SpokenText.sentences(text, language)).forEach(run::add) // a complete text: short sentences merge across the whole answer
        run.finish()
        return true
    }

    override fun stream(language: String?, done: (problem: String?) -> Unit): SpeechStream? = open(language, done)

    private fun open(language: String?, done: (String?) -> Unit): Run? {
        if (tts.unavailable() != null) return null
        val run = synchronized(this) { current?.let(::halt); Run(++generation, BufferedPlayer(EdgePlayer(GainPlayer(player())))).also { current = it } }
        worker.execute { play(run, language, done) }
        return run
    }

    override fun stop() { synchronized(this) { current?.let(::halt); current = null } }

    fun close() { stop(); worker.shutdownNow() }

    private fun halt(run: Run) { run.stopped = true; run.job?.cancel(); run.player.stop(); run.sentences.add(END) }

    private fun play(run: Run, language: String?, done: (String?) -> Unit) {
        var problem: String? = null
        try {
            var first = true
            while (problem == null) {
                val sentence = run.sentences.take()
                if (run.stopped) return
                if (sentence === END) break
                for (group in SpeechChunks.plan(listOf(sentence), first).map { it.take(TtsLimits.MAX_CHARS) }) {
                    if (run.stopped) return
                    val plan = try { tts.plan(SynthesisRequest(group, language = language?.substringBefore('-')?.lowercase())) }
                        catch (_: IllegalArgumentException) { tts.plan(SynthesisRequest(group)) } // a language the voice does not speak: its own default, never a silent skip
                    val job = try { tts.submit(identity, plan) { samples, rate -> !run.stopped && run.player.write(samples, rate) } }
                        catch (error: Exception) { problem = if (error is nodellm.core.QueueFull) "The queue is full; the answer was not read aloud." else (error.message ?: "Speech synthesis is unavailable."); break }
                    run.job = job
                    if (run.stopped) job.cancel()
                    val outcome = job.await(waitMillis) ?: run { job.cancel(); SynthesisOutcome.Failed("SYNTHESIS_TIMEOUT", "The voice did not start in time.") }
                    run.job = null
                    when (outcome) {
                        is SynthesisOutcome.Done -> Unit
                        is SynthesisOutcome.Cancelled -> if (run.stopped) return else { problem = run.player.failure ?: "The speech job was cancelled."; break }
                        is SynthesisOutcome.Failed -> { problem = outcome.message; break }
                    }
                    first = false
                }
            }
            if (problem == null && !run.stopped) run.player.finish()
            if (!run.stopped) run.player.failure?.let { problem = it }
        } catch (error: Exception) {
            problem = problem ?: "Speech output failed."
        } finally {
            val last = synchronized(this) { if (current === run) { current = null; true } else false }
            run.player.close()
            if (last && !run.stopped) done(problem)
        }
    }

    private companion object { val END = String() }
}

/**
 * Picks the speaker per answer: [primary] (the app's voice model) when [primaryReady], else [fallback] (a platform engine that may
 * exist on some phones). [unavailableReason] is null when either can speak, so the page offers hands-free exactly when something can.
 */
class ChoiceSpeaker(private val primary: Speaker, private val primaryReady: () -> Boolean, private val fallback: Speaker) : Speaker {
    @Volatile private var active: Speaker? = null

    override fun speak(text: String, language: String?, done: (String?) -> Unit): Boolean {
        val chosen = if (primaryReady()) primary else fallback
        active = chosen
        return chosen.speak(text, language, done)
    }

    /** Only the app's own voice streams; a platform fallback reads the whole answer at the end. */
    override fun stream(language: String?, done: (String?) -> Unit): SpeechStream? = if (primaryReady()) primary.stream(language, done).also { if (it != null) active = primary } else null

    override fun stop() { primary.stop(); fallback.stop(); active = null }

    override val unavailableReason: String? get() = if (primaryReady() || primary.unavailableReason == null) null else fallback.unavailableReason
}
