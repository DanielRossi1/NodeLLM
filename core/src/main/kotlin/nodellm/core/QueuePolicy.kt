package nodellm.core

/** Client-facing levels; the master lane is separate and always above every level. */
enum class PriorityLevel(val weight: Int) {
    LOW(25), NORMAL(50), HIGH(75);

    companion object {
        fun of(weight: Int): PriorityLevel = entries.firstOrNull { it.weight == weight }
            ?: throw IllegalArgumentException("Unknown priority level")
        /** A job's priority weight is endpoint level + client level: below two NORMALs is LOW, above is HIGH. */
        fun combined(weight: Int): PriorityLevel = when {
            weight < 2 * NORMAL.weight -> LOW
            weight > 2 * NORMAL.weight -> HIGH
            else -> NORMAL
        }
        fun named(name: String): PriorityLevel = entries.firstOrNull { it.name == name }
            ?: throw IllegalArgumentException("Unknown priority level")
        /** Earlier releases stored raw 0..100 key values; 0 was the old "Standard" profile. */
        fun legacyClient(weight: Int): PriorityLevel = entries.firstOrNull { it.weight == weight } ?: when {
            weight == 0 -> NORMAL
            weight < 20 -> LOW
            else -> HIGH
        }
        /** Earlier endpoint values defaulted to 50 on the same 0..100 scale. */
        fun legacyEndpoint(weight: Int): PriorityLevel = entries.minBy { kotlin.math.abs(it.weight - weight) }
    }
}

data class QueueLimits(
    val maximumQueued: Int = 32,
    val maximumOutstandingPerUser: Int = 4,
    val agingMillis: Long = 5_000,
    val retainedJobs: Int = 128,
    val maximumMasterQueued: Int = 8,
    val maximumAgingBonus: Int = 100
) {
    init {
        require(maximumQueued > 0 && maximumOutstandingPerUser > 0 && maximumMasterQueued > 0)
        require(agingMillis > 0 && maximumAgingBonus >= 0)
        require(retainedJobs >= maximumQueued + maximumMasterQueued + 1)
    }
}

object Endpoints {
    const val CHAT = "chat"
    const val CHAT_COMPLETIONS = "chat.completions"
    /** Tokenizer and prompt-count calls: they need the engine, so they wait in the same queue as generation. */
    const val TOKENS = "tokens"
    /** Image generation jobs: native work on the same worker and scheduler as chat. */
    const val IMAGES = "images"
    /** Speech-to-text jobs (`/v1/audio/transcriptions` and the voice turn's first stage). */
    const val AUDIO_TRANSCRIPTIONS = "audio.transcriptions"
    /** Text-to-speech jobs (node-rendered voice): they run in their own [Lane.AUDIO], beside a generation. */
    const val AUDIO_SPEECH = "audio.speech"
    val known = listOf(CHAT, CHAT_COMPLETIONS, TOKENS, IMAGES, AUDIO_TRANSCRIPTIONS, AUDIO_SPEECH)
}

/**
 * Execution lane of a queued job. Every job is in the one global queue (same priorities, limits and master rule), but a lane has its own
 * slot: [AUDIO] (text-to-speech) may run while an [INFERENCE] job (generation, speech-to-text, images, tokenizer calls) holds its slot, so a
 * spoken answer can start while the model still writes it. Inside a lane the order is the scheduler's (master first, then priority and aging).
 */
enum class Lane {
    INFERENCE, AUDIO;
    companion object { fun of(endpoint: String): Lane = if (endpoint == Endpoints.AUDIO_SPEECH) AUDIO else INFERENCE }
}

/** Endpoint levels are configured here; key levels are owned by the key registry. */
class QueuePolicy(private val clientLevel: (String) -> PriorityLevel = { PriorityLevel.NORMAL },
                  initial: Map<String, PriorityLevel> = emptyMap(),
                  private val persist: (Map<String, PriorityLevel>) -> Unit = {}) {
    private val endpoints = initial.filterKeys { it in Endpoints.known }.toMutableMap()

    @Synchronized
    fun configure(actor: Identity, channel: Channel, endpoint: String, level: PriorityLevel) {
        check(Access.mayAdminister(actor, channel)) { "Native master access required" }
        require(endpoint in Endpoints.known) { "Unknown endpoint" }
        persist(endpoints + (endpoint to level))
        endpoints[endpoint] = level
    }

    @Synchronized
    fun endpoints(): Map<String, PriorityLevel> = Endpoints.known.associateWith { endpoints[it] ?: PriorityLevel.NORMAL }

    fun priority(endpoint: String, client: String): Int {
        val endpointLevel = synchronized(this) { endpoints[endpoint] ?: PriorityLevel.NORMAL }
        return endpointLevel.weight + clientLevel(client).weight
    }
}
