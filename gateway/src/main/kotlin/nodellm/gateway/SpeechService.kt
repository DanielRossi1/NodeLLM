package nodellm.gateway

import nodellm.core.Endpoints
import nodellm.core.Identity
import nodellm.core.JobState
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Why a speech job ended. [stage] names the voice-chain stage that stopped ("stt"). */
sealed interface SpeechOutcome {
    data class Done(val transcription: Transcription) : SpeechOutcome
    data class Failed(val code: String, val message: String) : SpeechOutcome
    data object Cancelled : SpeechOutcome
}

/**
 * One queued transcription. [await] returns null when [timeoutMillis] passes first; the job keeps its place until cancelled.
 * [onSettled] runs exactly once, when the outcome is set (the residency policy counts queued transcriptions with it).
 */
class SpeechJob internal constructor(private val owner: Identity, private val jobs: JobEngine, private val onSettled: () -> Unit) {
    /** The queue id; set once the job is queued, before the caller can see this object. */
    @Volatile lateinit var id: String; internal set
    private val finished = CountDownLatch(1)
    private val stop = AtomicBoolean(false)
    @Volatile private var result: SpeechOutcome? = null
    @Volatile internal var stopNative: () -> Unit = {}

    internal val stopRequested: Boolean get() = stop.get()
    @Synchronized internal fun settle(outcome: SpeechOutcome) {
        if (result != null) return
        result = outcome
        onSettled() // before waiters wake: a returned await() always sees the residency count released
        finished.countDown()
    }

    fun outcome(): SpeechOutcome? = result
    fun await(timeoutMillis: Long): SpeechOutcome? = if (finished.await(timeoutMillis, TimeUnit.MILLISECONDS)) result else null
    /** Scheduler state of the job (QUEUED, RUNNING, ...), for status events. */
    fun state(): JobState? = jobs.scheduler.submitted(owner.userId, id)?.state

    /** Cancels a queued job (it never starts) or stops a running one; idempotent. A cancelled job reports [SpeechOutcome.Cancelled]. */
    fun cancel() {
        stop.set(true)
        jobs.cancelOwn(owner, id)
        // A key without the cancel scope cannot cancel in the scheduler; the flag still ends the job as soon as it starts.
        stopNative()
    }
}

/**
 * Speech-to-text jobs on the node's one global queue ([JobEngine.submitNative], endpoint `audio.transcriptions`): the
 * master's absolute priority, endpoint and key priorities, queue limits and cancellation apply as for chat. The audio
 * is the final immutable utterance; the engine call is blocking and never streams partial text.
 */
class SpeechService(private val jobs: JobEngine, private val holder: SpeechEngineHolder, private val vad: SpeechVadSource? = null,
                    /** Device-local diagnostics for failures whose text clients never see (the app writes it to the system log). */
                    private val diagnose: (String) -> Unit = {},
                    /** One line per finished job (queue wait, audio, engine time, real-time factor, threads, language); never carries audio or text. */
                    private val trace: (String) -> Unit = {}, private val clock: () -> Long = System::nanoTime) : AutoCloseable {
    override fun close() = holder.close()

    fun unavailable(): String? = holder.unavailable()

    /** Prepares the engine for a voice flow that is starting; not a queued job (see [SpeechEngineHolder.warm]). */
    fun warm(): SpeechWarmResult = holder.warm()

    /** Memory pressure: unloads the engine when nothing uses it (see [SpeechEngineHolder.trim]). */
    fun trim(): Boolean = holder.trim()

    /** Stable code of [unavailable] (`NO_MODEL`, `ENGINE_UNAVAILABLE`, `STARTING`), or null when speech is available. */
    fun unavailableCode(): String? = holder.unavailableCode()

    /**
     * View for capabilities; never exposes file paths. `vad` is "on" or "off" (VAD is an optional second stage, so "off" does not
     * make speech unavailable). [detail] (master only) adds the native library's own error and the reason VAD is off.
     */
    fun status(detail: Boolean = false): Map<String, Any?> {
        val state = vad?.probe() ?: SpeechVadState.Missing("No voice-activity source is configured.")
        return mapOf("available" to (holder.unavailable() == null), "reason" to holder.unavailable(), "code" to holder.unavailableCode(), "model" to holder.modelId(),
            "vad" to if (state is SpeechVadState.Ready) "on" else "off") +
            (if (detail) mapOf("engineError" to holder.libraryError(), "vadReason" to (state as? SpeechVadState.Missing)?.reason) else emptyMap())
    }

    /** Queues [audio] for transcription as [identity]. Throws QueueFull, IllegalStateException when unavailable or stopped. */
    fun submit(identity: Identity, audio: DecodedAudio, language: String? = null, translate: Boolean = false): SpeechJob {
        holder.unavailable()?.let { throw IllegalStateException(it) }
        holder.transcriptionQueued()
        val job = SpeechJob(identity, jobs, holder::transcriptionSettled)
        val queuedAt = clock()
        val native = NativeWork({ cancelled -> run(job, audio, language, translate, cancelled, (clock() - queuedAt) / 1_000_000) }, { running ->
            if (running) job.stopNative() else job.settle(SpeechOutcome.Cancelled)
        })
        try {
            job.id = jobs.submitNative(identity, Endpoints.AUDIO_TRANSCRIPTIONS, native).id
        } catch (error: Throwable) {
            diagnose("transcription failed: ${error.javaClass.name}: ${error.message}")
            job.settle(SpeechOutcome.Cancelled) // never queued: release the residency count, then report the refusal
            throw error
        }
        return job
    }

    private fun jobLine(audio: DecodedAudio, language: String?, queueWaitMillis: Long, loadMillis: Long, threads: Int, result: Transcription): String {
        val audioSeconds = audio.samples.size.toDouble() / audio.sampleRate
        val factor = if (audioSeconds > 0) result.processingMs / 1000.0 / audioSeconds else 0.0
        return "stt queueWaitMs=$queueWaitMillis loadMs=$loadMillis audioS=${"%.2f".format(java.util.Locale.ROOT, audioSeconds)} whisperMs=${result.processingMs} " +
            "rtf=${"%.2f".format(java.util.Locale.ROOT, factor)} threads=$threads language=${language ?: "auto"} detected=${result.language.ifEmpty { "-" }}"
    }

    private fun run(job: SpeechJob, audio: DecodedAudio, language: String?, translate: Boolean, cancelled: () -> Boolean, queueWaitMillis: Long): Boolean {
        if (job.stopRequested || cancelled()) { job.settle(SpeechOutcome.Cancelled); return false }
        try {
            val loadStart = clock()
            val engine = holder.acquire()
            val loadMillis = (clock() - loadStart) / 1_000_000
            job.stopNative = { engine.cancel() }
            if (job.stopRequested || cancelled()) { job.settle(SpeechOutcome.Cancelled); return false }
            // A cancel that landed before the engine took its own ticket is repeated until the call ends (StopWatch).
            val transcription = StopWatch(job::stopRequested, engine::cancel).use { engine.transcribe(audio.samples, audio.sampleRate, language, translate) }
            // A cancel that arrived during the call wins: the result is discarded so a stopped chain never continues.
            if (job.stopRequested || cancelled()) { job.settle(SpeechOutcome.Cancelled); return false }
            trace(jobLine(audio, language, queueWaitMillis, loadMillis, engine.threads, transcription))
            job.settle(SpeechOutcome.Done(transcription))
            return true
        } catch (_: SpeechCancelled) {
            job.settle(SpeechOutcome.Cancelled)
        } catch (error: IllegalArgumentException) {
            job.settle(SpeechOutcome.Failed("INVALID_AUDIO", error.message ?: "The audio cannot be transcribed."))
        } catch (error: Exception) {
            // The engine's own message can name files on the device, so clients only get the generic cause.
            diagnose("transcription failed: ${error.javaClass.name}: ${error.message}")
            job.settle(SpeechOutcome.Failed("TRANSCRIPTION_FAILED", "Transcription failed. Check the speech model and free RAM."))
        } catch (error: Throwable) {
            job.settle(SpeechOutcome.Failed("TRANSCRIPTION_FAILED", "Transcription failed unexpectedly. Check free RAM."))
            if (error is VirtualMachineError && error !is StackOverflowError && error !is OutOfMemoryError) throw error
        } finally {
            job.stopNative = {}
            // The job must never be left waiting: an unexpected exit settles as a failure.
            job.settle(SpeechOutcome.Failed("TRANSCRIPTION_FAILED", "Transcription ended without a result."))
        }
        return false
    }
}
