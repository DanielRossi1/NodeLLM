package nodellm.gateway

/**
 * Bounds the requests one key may hold open at the same time (a blocking completion, transcription, speech or image call keeps an
 * HTTP worker until it ends), and optionally all keys together. The per-key bound keeps one low-priority key from taking every slot
 * before the queue can order the requests: the global bound is sized above the queue's own capacity, so queue priorities and
 * queue limits decide first. The master is never limited by callers of this class.
 */
class ConcurrencyGate(private val perKey: Int, private val globalCap: () -> Int = { Int.MAX_VALUE }) {
    init { require(perKey >= 1) }
    private val held = HashMap<String, Int>()
    private var total = 0

    /** False when the key already holds [perKey] slots or every key together hold the global cap. */
    @Synchronized fun tryAcquire(key: String): Boolean {
        if (total >= globalCap() || (held[key] ?: 0) >= perKey) return false
        held[key] = (held[key] ?: 0) + 1; total++
        return true
    }

    @Synchronized fun release(key: String) {
        val count = held[key] ?: return
        if (count <= 1) held.remove(key) else held[key] = count - 1
        total--
    }

    @Synchronized fun holding(key: String): Int = held[key] ?: 0

    companion object {
        /** Seconds a refused client is told to wait before retrying a call that holds a worker for a long time. */
        const val RETRY_AFTER_SECONDS = 5
        fun refusal(code: String, message: String): Reply =
            Reply.error(429, code, message).copy(headers = mapOf("Retry-After" to RETRY_AFTER_SECONDS.toString()))
    }
}
