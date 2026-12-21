package nodellm.gateway

/** Idle time without a synthesis or a pin after which the voice engine is unloaded. */
const val TTS_IDLE_UNLOAD_MILLIS = 5L * 60L * 1000L

/**
 * The text-to-speech engine of this node, loaded from the master's active voice model. The model is read on the worker inside the
 * queued job, never on a request thread, and reloaded when the selected package changes. Residency is [IdleResident]: unloaded after
 * [idleUnloadMillis] with no queued or running synthesis and no pin (a hands-free session pins it).
 * [library] is the platform library state (null when the native library loaded), [active] the master's selection, [create] builds and
 * loads the engine for a selection, [starting] is true until the platform has read the model library after a cold start.
 */
class TtsEngineHolder(private val library: () -> String?, private val active: ActiveTtsModel,
                      private val create: (ActiveTtsModelRef) -> TextToSpeech,
                      tasks: DelayedTasks = ThreadDelayedTasks(), private val idleUnloadMillis: Long = TTS_IDLE_UNLOAD_MILLIS,
                      keepLoaded: () -> Boolean = { false }, private val starting: () -> Boolean = { false }) : AutoCloseable {
    private val resident = IdleResident<TextToSpeech>(tasks, idleUnloadMillis, keepLoaded)

    /** Null when a synthesis can be attempted, otherwise the actionable reason it cannot. */
    fun unavailable(): String? = when (unavailableCode()) {
        null -> null
        CODE_ENGINE_UNAVAILABLE -> ENGINE_UNAVAILABLE
        CODE_STARTING -> STARTING
        else -> NO_MODEL
    }

    /** Stable code of [unavailable] for clients: [CODE_ENGINE_UNAVAILABLE], [CODE_STARTING], [CODE_NO_MODEL], or null when available. */
    fun unavailableCode(): String? = when {
        library() != null -> CODE_ENGINE_UNAVAILABLE
        starting() -> CODE_STARTING
        active.current() == null -> CODE_NO_MODEL
        else -> null
    }

    /** The selection to synthesise with, or null when unavailable. */
    fun selection(): ActiveTtsModelRef? = if (library() != null) null else active.current()

    /** The engine for the current selection, loading it when it is not resident or the package changed. Called from the queued job only. */
    fun acquire(): TextToSpeech {
        unavailable()?.let { throw IllegalStateException(it) }
        val chosen = active.current() ?: throw IllegalStateException(NO_MODEL)
        return resident.acquire("${chosen.id}:${chosen.quality}") { create(chosen) } // a quality change reloads: the denoising steps belong to the engine
    }

    fun synthesisQueued() = resident.queued()
    fun synthesisSettled() = resident.settled()
    fun pin(): AutoCloseable = resident.pin()
    fun loaded(): Boolean = resident.resident()
    fun libraryError(): String? = library()
    override fun close() = resident.close()

    companion object {
        const val CODE_NO_MODEL = "NO_MODEL"
        const val CODE_STARTING = "STARTING"
        const val CODE_ENGINE_UNAVAILABLE = "ENGINE_UNAVAILABLE"
        const val NO_MODEL = "No voice model is installed. Download one in Models > Text to speech."
        const val STARTING = "Voice model is loading…"
        const val ENGINE_UNAVAILABLE = "Text-to-speech is unavailable on this device"
    }
}
