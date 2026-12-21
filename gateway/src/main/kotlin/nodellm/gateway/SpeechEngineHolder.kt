package nodellm.gateway

import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Idle time without a transcription or a pin after which the speech engine is unloaded (docs/speech.md, "Residency"). */
const val SPEECH_IDLE_UNLOAD_MILLIS = 5L * 60L * 1000L

/** Runs a task after a delay. The returned function cancels the task when it has not run yet; calling it late is harmless. */
interface DelayedTasks : AutoCloseable {
    fun after(delayMillis: Long, task: () -> Unit): () -> Unit
    override fun close() {}
}

/** Production scheduler: one daemon thread, created on first use, stopped by [close]. */
class ThreadDelayedTasks : DelayedTasks {
    private val executor = ScheduledThreadPoolExecutor(1) { task -> Thread(task, "nodellm-speech-idle").apply { isDaemon = true } }

    override fun after(delayMillis: Long, task: () -> Unit): () -> Unit {
        if (executor.isShutdown) return {}
        val future = executor.schedule(Runnable { task() }, delayMillis, TimeUnit.MILLISECONDS)
        return { future.cancel(false) }
    }

    override fun close() { executor.shutdownNow() }
}

/** Minimum time between two warm-ups the holder starts, whoever asks (a page that calls it in a loop cannot make the node load and exercise the model repeatedly). */
const val SPEECH_WARM_MIN_INTERVAL_MILLIS = 10_000L

/** What [SpeechEngineHolder.warm] did with a request; [wire] is the word the API returns. */
enum class SpeechWarmResult(val wire: String) {
    /** A warm-up was started in the background. */
    STARTED("warming"),
    /** One is already running. */
    WARMING("warming"),
    /** The resident engine was already warmed; nothing to do. */
    READY("ready"),
    /** Not started: a transcription is queued or running, the node is busy with the language model, or RAM is short. */
    SKIPPED("skipped"),
    /** Not started: asked again within [SPEECH_WARM_MIN_INTERVAL_MILLIS]. */
    THROTTLED("throttled"),
    /** No speech model or no engine: nothing to warm. */
    UNAVAILABLE("unavailable"),
}

/** Where the speech engine stands. [wire] is the name Status shows: `none`, `on_demand`, `pinned` or `loaded`. */
enum class SpeechModelState(val wire: String) {
    /** No speech model is selected. */
    NONE("none"),
    /** Selected but not in RAM, not pinned: it is loaded by the next transcription. */
    ON_DEMAND("on_demand"),
    /** Not in RAM yet, but a hands-free session pins it: the next voice turn loads it without an idle unload in between. */
    PINNED("pinned"),
    /** In RAM now. */
    LOADED("loaded"),
}

/** Snapshot of the residency for Status: [pins] counts the active hands-free sessions. */
data class SpeechResidency(val state: SpeechModelState, val loaded: Boolean, val pins: Int, val idleUnloadMillis: Long)

/**
 * The speech-to-text engine of this node, loaded from the master's active speech model. The model is read on the worker inside
 * the queued job, never on a request thread, and reloaded when the configured path changes.
 *
 * Residency policy (docs/speech.md, "Residency"): the engine is unloaded after [idleUnloadMillis] with no queued or running
 * transcription and no pin. A pin (one per active hands-free session, counted) keeps it loaded. Unloading only happens while
 * [outstanding] is zero, and [outstanding] counts every transcription from queueing until it settles, so an unload never races
 * a running or queued job; a transcription after an unload reloads the model in its own job. [library] is the platform library
 * state (null when the native library loaded), [modelPath] the master's active speech model path (null or blank when none),
 * [exists] the platform's file check, [create] builds and loads the engine for a model path, [tasks] schedules the idle timer.
 * [keepLoaded] is the residency decision (SpeechResidencyPolicy): while it is true the idle timer never unloads the engine.
 */
class SpeechEngineHolder(private val library: () -> String?, private val modelPath: () -> String?,
                         private val exists: (String) -> Boolean,
                         private val create: (modelPath: String) -> SpeechToText = { path -> WhisperSpeechToText().also { it.load(path) } },
                         private val tasks: DelayedTasks = ThreadDelayedTasks(),
                         private val idleUnloadMillis: Long = SPEECH_IDLE_UNLOAD_MILLIS,
                         private val keepLoaded: () -> Boolean = { false },
                         /** True until the platform has read the model library after a cold start; the engine then reports [STARTING], not [NO_MODEL]. */
                         private val starting: () -> Boolean = { false },
                         /** Platform veto of a warm-up: false while the language model is working or the RAM plan says the engine does not fit. */
                         private val warmAllowed: () -> Boolean = { true },
                         /** Runs a warm-up off the caller's thread; the default is one short-lived daemon thread. */
                         private val background: (() -> Unit) -> Unit = { work -> Thread(work, "nodellm-speech-warm").apply { isDaemon = true }.start() },
                         private val clockMillis: () -> Long = { System.nanoTime() / 1_000_000L },
                         /** Device-local diagnostics (load and warm-up times, failures); never carries audio or text. */
                         private val log: (String) -> Unit = {}) : AutoCloseable {
    private var engine: SpeechToText? = null
    private var loadedPath: String? = null
    /** Set by [close]; after it [acquire] refuses, so no engine can be created that nothing will ever close. */
    private var closed = false
    /** Transcriptions queued or running; zero is the only state in which the engine may be closed by the idle timer. */
    private var outstanding = 0
    private var pins = 0
    private var cancelIdle: (() -> Unit)? = null
    /** Bumped on every arm and disarm, so a timer that fires after being cancelled does nothing. */
    private var idleToken = 0L
    /** Serializes engine creation, so a warm-up and a queued transcription never load the model twice. */
    private val loadLock = Any()
    private var warming = false
    private var warmAborted = false
    private var warmedEngine: SpeechToText? = null
    private var lastWarmStart: Long? = null

    /** Null when a transcription can be attempted, otherwise the actionable reason it cannot. */
    fun unavailable(): String? {
        if (library() != null) return ENGINE_UNAVAILABLE
        if (starting()) return STARTING
        val path = modelPath()?.takeIf { it.isNotBlank() } ?: return NO_MODEL
        return if (exists(path)) null else NO_MODEL
    }

    /** Stable code of [unavailable] for clients: [CODE_ENGINE_UNAVAILABLE], [CODE_NO_MODEL], or null when available. */
    fun unavailableCode(): String? = when {
        library() != null -> CODE_ENGINE_UNAVAILABLE
        starting() -> CODE_STARTING
        unavailable() != null -> CODE_NO_MODEL
        else -> null
    }

    /**
     * The engine for the current setting, loading it when it is not resident or the path changed. Called from the queued job only,
     * so no other job can run beside it. The load happens outside the lock so that [residency] stays responsive.
     */
    fun acquire(): SpeechToText {
        unavailable()?.let { throw IllegalStateException(it) }
        val path = modelPath()!!
        synchronized(loadLock) {
            synchronized(this) {
                check(!closed) { CLOSED }
                engine?.takeIf { loadedPath == path }?.let { return it }
                unload("model-changed")
            }
            val started = clockMillis()
            val created = create(path)
            log("stt model loaded loadMs=${clockMillis() - started}")
            synchronized(this) {
                if (closed) {
                    created.close()
                    throw IllegalStateException(CLOSED)
                }
                engine = created
                loadedPath = path
            }
            return created
        }
    }

    /**
     * Starts loading and exercising the engine in the background so the first transcription of a voice flow does not pay for it
     * (docs/speech.md, "Warm-up"). It is not a job and never enters the queue: it yields to real work, because it does nothing while a
     * transcription is outstanding or [warmAllowed] is false, and a transcription queued meanwhile aborts it ([transcriptionQueued]).
     * Idempotent while the engine stays loaded, one at a time, and at most one start per [SPEECH_WARM_MIN_INTERVAL_MILLIS].
     */
    fun warm(): SpeechWarmResult {
        if (unavailable() != null) return SpeechWarmResult.UNAVAILABLE
        synchronized(this) {
            if (closed) return SpeechWarmResult.UNAVAILABLE
            if (warming) return SpeechWarmResult.WARMING
            if (engine != null && engine === warmedEngine && loadedPath == modelPath()) return SpeechWarmResult.READY
            if (outstanding > 0) return SpeechWarmResult.SKIPPED
            val now = clockMillis()
            if (lastWarmStart?.let { now - it < SPEECH_WARM_MIN_INTERVAL_MILLIS } == true) return SpeechWarmResult.THROTTLED
            if (!warmAllowed()) return SpeechWarmResult.SKIPPED
            lastWarmStart = now
            warming = true
            warmAborted = false
            disarmIdle()
        }
        try {
            background(::runWarm)
        } catch (error: Throwable) {
            finishWarm()
            throw error
        }
        return SpeechWarmResult.STARTED
    }

    private fun runWarm() {
        val started = clockMillis()
        try {
            val loadStart = clockMillis()
            val target = acquire()
            val loadMs = clockMillis() - loadStart
            val proceed = synchronized(this) { !closed && !warmAborted && outstanding == 0 && engine === target }
            if (!proceed) { log("stt warm-up skipped loadMs=$loadMs (a transcription or a close came first)"); return }
            val completed = target.warm()
            synchronized(this) { if (completed && !warmAborted && engine === target) warmedEngine = target }
            log("stt warm-up ${if (completed) "done" else "cancelled"} loadMs=$loadMs warmMs=${clockMillis() - started - loadMs}")
        } catch (error: Throwable) {
            log("stt warm-up failed: ${error.javaClass.name}: ${error.message}")
            if (error is VirtualMachineError && error !is OutOfMemoryError && error !is StackOverflowError) throw error
        } finally {
            finishWarm()
        }
    }

    private fun finishWarm() = synchronized(this) {
        warming = false
        armIdleIfFree()
    }

    /**
     * Memory pressure (Android onTrimMemory): unloads the engine when nothing needs it, whatever the residency decision says. A
     * transcription, a pin (a voice session in progress) or a running warm-up keeps it; a warm-up is aborted instead and the engine is
     * left for the next trim. The next transcription reloads it. Returns true when the engine was unloaded.
     */
    @Synchronized fun trim(): Boolean {
        if (warming) { warmAborted = true; engine?.cancel(); return false }
        if (engine == null || outstanding > 0 || pins > 0) return false
        disarmIdle()
        unload("trim")
        return true
    }

    /** A transcription was queued. Must be balanced by exactly one [transcriptionSettled]; queueing disarms the idle timer. */
    @Synchronized fun transcriptionQueued() {
        outstanding++
        disarmIdle()
        // A warm-up in flight gives way: it must not hold the engine's run slot in front of this transcription.
        if (warming) { warmAborted = true; engine?.cancel() }
    }

    /** A queued transcription ended (done, failed, cancelled or never started). Re-arms the idle timer when nothing else holds the model. */
    @Synchronized fun transcriptionSettled() {
        check(outstanding > 0) { "transcriptionSettled without a queued transcription" }
        outstanding--
        armIdleIfFree()
    }

    /**
     * Keeps the model loaded and the idle timer off until the returned handle is closed. Pins are counted: two hands-free sessions
     * hold two pins, and each handle releases its own pin once (closing it again changes nothing).
     */
    @Synchronized fun pin(): AutoCloseable {
        pins++
        disarmIdle()
        var released = false
        return AutoCloseable {
            synchronized(this@SpeechEngineHolder) {
                if (!released) { released = true; pins--; armIdleIfFree() }
            }
        }
    }

    /**
     * Frees the engine before its model file is deleted. Returns the reason the model cannot be released now, or null once nothing holds
     * the weights: a hands-free pin (the next voice turn needs the file), a queued or running transcription and a warm-up all refuse.
     */
    @Synchronized fun releaseForRemoval(): String? {
        if (pins > 0) return REMOVAL_PINNED
        if (outstanding > 0 || warming) return REMOVAL_BUSY
        disarmIdle()
        unload("removed")
        return null
    }

    /** Residency for Status and RAM planning. */
    @Synchronized fun residency(): SpeechResidency {
        val state = when {
            engine != null -> SpeechModelState.LOADED
            modelPath()?.isNotBlank() != true -> SpeechModelState.NONE
            pins > 0 -> SpeechModelState.PINNED
            else -> SpeechModelState.ON_DEMAND
        }
        return SpeechResidency(state, engine != null, pins, idleUnloadMillis)
    }

    /** Why the native library did not load; for the master's diagnostics only (it may name system paths). */
    fun libraryError(): String? = library()
    /** Id of the configured model (its file name without extension and the `ggml-` prefix), or null when none is set. */
    fun modelId(): String? = modelPath()?.takeIf { it.isNotBlank() }?.substringAfterLast('/')?.substringAfterLast('\\')?.substringBeforeLast('.')?.removePrefix("ggml-")

    @Synchronized override fun close() {
        closed = true
        disarmIdle()
        unload("close")
        tasks.close()
    }

    private fun armIdleIfFree() {
        disarmIdle()
        if (outstanding > 0 || pins > 0 || engine == null || warming || keepLoaded()) return
        val token = idleToken
        cancelIdle = tasks.after(idleUnloadMillis) { onIdle(token) }
    }

    private fun disarmIdle() {
        idleToken++
        cancelIdle?.invoke()
        cancelIdle = null
    }

    private fun onIdle(token: Long) {
        synchronized(this) {
            if (token != idleToken) return
            cancelIdle = null
            if (outstanding == 0 && pins == 0 && !warming && !keepLoaded()) unload("idle")
        }
    }

    private fun unload(reason: String) {
        if (engine != null) log("stt model unloaded reason=$reason")
        engine?.close()
        engine = null
        loadedPath = null
        warmedEngine = null
    }

    companion object {
        const val CODE_NO_MODEL = "NO_MODEL"
        const val CODE_STARTING = "STARTING"
        const val STARTING = "Speech model is loading…"
        const val CODE_ENGINE_UNAVAILABLE = "ENGINE_UNAVAILABLE"
        const val NO_MODEL = "No speech-to-text model is installed"
        const val ENGINE_UNAVAILABLE = "Speech-to-text is unavailable on this device"
        const val CLOSED = "Speech engine closed"
        const val REMOVAL_PINNED = "A hands-free session is using this speech model. End the session, then remove it."
        const val REMOVAL_BUSY = "This speech model is transcribing right now. Wait for it to finish, then remove it."
    }
}
