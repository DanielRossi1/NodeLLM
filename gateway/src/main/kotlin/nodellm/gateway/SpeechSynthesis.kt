package nodellm.gateway

import nodellm.core.Endpoints
import nodellm.core.Identity
import nodellm.core.JobState
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Why a synthesis job ended. */
sealed interface SynthesisOutcome {
    data class Done(val result: TtsResult) : SynthesisOutcome
    data class Failed(val code: String, val message: String) : SynthesisOutcome
    data object Cancelled : SynthesisOutcome
}

/** What to say. A null [voice], [speed] or [language] takes the master's selection and the package default. */
data class SynthesisRequest(val text: String, val voice: Int? = null, val speed: Float? = null, val language: String? = null)

/**
 * One queued synthesis. [await] returns null when [timeoutMillis] passes first; the job keeps its place until cancelled.
 * [onSettled] runs exactly once, when the outcome is set (the residency count of queued syntheses is released with it).
 */
class SynthesisJob internal constructor(private val owner: Identity, private val jobs: JobEngine, private val onSettled: () -> Unit) {
    /** The queue id; set once the job is queued, before the caller can see this object. */
    @Volatile lateinit var id: String; internal set
    private val finished = CountDownLatch(1)
    private val stop = AtomicBoolean(false)
    @Volatile private var result: SynthesisOutcome? = null
    @Volatile internal var stopNative: () -> Unit = {}

    internal val stopRequested: Boolean get() = stop.get()
    @Synchronized internal fun settle(outcome: SynthesisOutcome) {
        if (result != null) return
        result = outcome
        onSettled()
        finished.countDown()
    }

    fun outcome(): SynthesisOutcome? = result
    fun await(timeoutMillis: Long): SynthesisOutcome? = if (finished.await(timeoutMillis, TimeUnit.MILLISECONDS)) result else null
    fun state(): JobState? = jobs.scheduler.submitted(owner.userId, id)?.state

    /** Cancels a queued job (it never starts) or stops a running one; idempotent. A cancelled job reports [SynthesisOutcome.Cancelled]. */
    fun cancel() {
        stop.set(true)
        jobs.cancelOwn(owner, id)
        stopNative()
    }
}

/**
 * Text-to-speech jobs on the node's one global queue ([JobEngine.submitNative], endpoint `audio.speech`): the master's absolute priority,
 * endpoint and key priorities, queue limits and cancellation apply as for chat. A voice turn calls [submit] only after the language-model
 * job of that turn completed (docs/speech.md), so synthesis never overlaps its own generation; the whole synthesis is one job that
 * streams chunks to the caller's [PcmSink] while it runs.
 */
class TtsService(private val jobs: JobEngine, private val holder: TtsEngineHolder,
                 private val diagnose: (String) -> Unit = {}, private val trace: (String) -> Unit = {},
                 private val clock: () -> Long = System::nanoTime) : AutoCloseable {
    override fun close() = holder.close()

    fun unavailable(): String? = holder.unavailable()

    /** View for capabilities; never exposes file paths. [detail] (master only) adds the native library's own error. */
    fun status(detail: Boolean = false): Map<String, Any?> {
        val chosen = holder.selection()
        val code = holder.unavailableCode()
        val view = mapOf("available" to (code == null), "reason" to holder.unavailable(), "code" to code, "model" to chosen?.displayName,
            "languages" to chosen?.manifest?.languages, "defaultLanguage" to chosen?.manifest?.defaultLanguage, "sampleRate" to chosen?.manifest?.sampleRate,
            "voices" to chosen?.manifest?.voices?.map { mapOf("id" to it.id, "name" to it.name) })
        return view + (if (detail) mapOf("engineError" to holder.libraryError()) else emptyMap())
    }

    /**
     * Fields a voice turn's `speak` event gains while a voice model is active: `audio: "node"` plus the master's selected voice name and
     * speed. The browser then requests `POST /v1/audio/speech` itself (docs/speech.md). Empty when no voice model can speak.
     */
    fun speakHint(): Map<String, Any?> {
        val chosen = holder.selection()
        if (holder.unavailableCode() != null || chosen == null) return emptyMap()
        return mapOf("audio" to "node", "voice" to chosen.manifest.voices.firstOrNull { it.id == chosen.voice }?.name, "speed" to chosen.speed)
    }

    /** Validates [request] against the selected package: the text limit, a known voice, a rate in range, a supported language. */
    fun plan(request: SynthesisRequest): SynthesisPlan {
        val chosen = holder.selection() ?: throw IllegalStateException(holder.unavailable() ?: TtsEngineHolder.NO_MODEL)
        val text = request.text.trim()
        require(text.isNotEmpty()) { "There is no text to speak." }
        require(text.length <= TtsLimits.MAX_CHARS) { "The text is longer than ${TtsLimits.MAX_CHARS} characters." }
        val voice = request.voice ?: chosen.voice
        require(chosen.manifest.voices.any { it.id == voice }) { "Unknown voice $voice." }
        val speed = request.speed ?: chosen.speed
        require(speed in SPEED_RANGE) { "The speed must be between ${SPEED_RANGE.start} and ${SPEED_RANGE.endInclusive}." }
        val language = request.language?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: chosen.manifest.defaultLanguage
        require(language in chosen.manifest.languages) { "The voice model does not speak '$language'." }
        return SynthesisPlan(text, voice, speed, language)
    }

    /** Queues [plan] as [identity] with a sink that cannot be rewound: the job is never preempted by a master synthesis. */
    fun submit(identity: Identity, plan: SynthesisPlan, sink: PcmSink): SynthesisJob = submit(identity, plan, null, sink)

    /**
     * Queues [plan] as [identity]; audio goes to [sink] on the worker. Throws QueueFull, IllegalStateException when unavailable or stopped.
     * A client job with [onRestart] may be preempted by a master synthesis: it stops at its next chunk, [onRestart] must discard what the sink received so far,
     * and the job synthesises again from the start. Without it (a sink that already played or sent audio) the job is never preempted.
     */
    fun submit(identity: Identity, plan: SynthesisPlan, onRestart: (() -> Unit)?, sink: PcmSink): SynthesisJob {
        holder.unavailable()?.let { throw IllegalStateException(it) }
        holder.synthesisQueued()
        val job = SynthesisJob(identity, jobs, holder::synthesisSettled)
        val queuedAt = clock()
        lateinit var native: NativeWork
        native = NativeWork({ cancelled -> run(job, plan, sink, cancelled, { native.preempted }, (clock() - queuedAt) / 1_000_000) }, { running ->
            if (running) job.stopNative() else job.settle(SynthesisOutcome.Cancelled)
        }, onRestart.takeIf { identity.role != nodellm.core.Role.MASTER })
        try {
            job.id = jobs.submitNative(identity, Endpoints.AUDIO_SPEECH, native).id
        } catch (error: Throwable) {
            diagnose("synthesis not queued: ${error.javaClass.name}: ${error.message}")
            job.settle(SynthesisOutcome.Cancelled)
            throw error
        }
        return job
    }

    private fun run(job: SynthesisJob, plan: SynthesisPlan, sink: PcmSink, cancelled: () -> Boolean, preempted: () -> Boolean, queueWaitMillis: Long): Boolean {
        if (job.stopRequested || cancelled()) { job.settle(SynthesisOutcome.Cancelled); return false }
        try {
            val engine = holder.acquire()
            job.stopNative = { engine.cancel() }
            if (job.stopRequested || cancelled()) { job.settle(SynthesisOutcome.Cancelled); return false }
            // A stop request also ends the call from inside: the sink is the engine's only callback.
            // The engine clears its own cancel flag when a call starts: a stop that arrived just before is repeated until the call ends (StopWatch).
            val result = StopWatch(job::stopRequested, engine::cancel).use {
                engine.synthesize(plan.text, plan.voice, plan.speed, plan.language) { samples, rate ->
                    !job.stopRequested && !cancelled() && !preempted() && sink.accept(samples, rate)
                }
            }
            if (preempted() && !job.stopRequested && !cancelled()) return false // requeued by the engine: not settled, it runs again
            if (job.stopRequested || cancelled()) { job.settle(SynthesisOutcome.Cancelled); return false }
            trace("tts queueWaitMs=$queueWaitMillis chars=${plan.text.length} audioMs=${result.audioMillis} genMs=${result.processingMillis} " +
                "firstAudioMs=${result.firstAudioMillis} rtf=${"%.2f".format(java.util.Locale.ROOT, result.realTimeFactor)} threads=${engine.threads} language=${plan.language}")
            job.settle(SynthesisOutcome.Done(result))
            return true
        } catch (_: TtsCancelled) {
            if (preempted() && !job.stopRequested && !cancelled()) return false
            job.settle(SynthesisOutcome.Cancelled)
        } catch (error: IllegalArgumentException) {
            job.settle(SynthesisOutcome.Failed("INVALID_TEXT", error.message ?: "The text cannot be spoken."))
        } catch (error: Exception) {
            // The engine's own message can name files on the device, so clients only get the generic cause.
            diagnose("synthesis failed: ${error.javaClass.name}: ${error.message}")
            job.settle(SynthesisOutcome.Failed("SYNTHESIS_FAILED", "Speech synthesis failed. Check the voice model and free RAM."))
        } catch (error: Throwable) {
            job.settle(SynthesisOutcome.Failed("SYNTHESIS_FAILED", "Speech synthesis failed unexpectedly. Check free RAM."))
            if (error is VirtualMachineError && error !is StackOverflowError && error !is OutOfMemoryError) throw error
        } finally {
            job.stopNative = {}
            if (!(preempted() && !job.stopRequested && !cancelled())) job.settle(SynthesisOutcome.Failed("SYNTHESIS_FAILED", "Speech synthesis ended without a result."))
        }
        return false
    }

    companion object {
        val SPEED_RANGE = nodellm.core.TtsModelSelection.MIN_SPEED..nodellm.core.TtsModelSelection.MAX_SPEED
    }
}

/** A validated request: trimmed text, a known voice, a speed in range and a supported language. */
data class SynthesisPlan(val text: String, val voice: Int, val speed: Float, val language: String)
