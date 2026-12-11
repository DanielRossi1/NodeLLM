package nodellm.core

/** Client-facing levels; the master lane is separate and always above every level. */
enum class PriorityLevel(val weight: Int) {
    LOW(25), NORMAL(50), HIGH(75);

    companion object {
        fun of(weight: Int): PriorityLevel = entries.firstOrNull { it.weight == weight }
            ?: throw IllegalArgumentException("Unknown priority level")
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
    val known = listOf(CHAT, CHAT_COMPLETIONS, TOKENS)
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
