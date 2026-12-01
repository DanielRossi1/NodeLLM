package nodellm.gateway

import kotlin.math.ceil

/** Node-level request budgets per API key. Not configurable from the phone yet: the constants are the policy. */
object RequestLimits {
    const val PER_KEY_PER_MINUTE = 60
    /** Status polls of the caller's own job or run (about 150 per minute at the web client's 400 ms interval). */
    const val POLL_PER_KEY_PER_MINUTE = 600
    /** Chunk upload, status and completion of attachments: a 16 MiB file needs about 340 chunks of 48 KiB. */
    const val ATTACHMENT_PER_KEY_PER_MINUTE = 1200
    const val ATTACHMENT_BURST = 400
    /** Buckets kept at once; the least recently used key is forgotten first, so the map cannot grow without bound. */
    const val MAX_BUCKETS = 4096
    private val statusPoll = Regex("/api/(?:jobs|conversations/runs|admissions)/[0-9a-zA-Z-]{1,64}")
    private val attachmentStatus = Regex("/api/attachments/[0-9a-f-]{36}")
    private val attachmentComplete = Regex("/api/attachments/[0-9a-f-]{36}/complete")

    /** Read-only GET of one job, run or admission receipt: it creates no work, so it has its own budget. */
    fun isStatusPoll(method: String, path: String) = method == "GET" && statusPoll.matches(path)

    /** Chunk upload, status of one attachment and its completion; session creation stays in the generation budget. */
    fun isAttachmentTransfer(method: String, path: String) = when (method) {
        "GET" -> attachmentStatus.matches(path)
        "PUT" -> AttachmentRoutes.isChunk(method, path)
        "POST" -> attachmentComplete.matches(path)
        else -> false
    }

    fun budgetOf(method: String, path: String) = when {
        isStatusPoll(method, path) -> RequestBudget.STATUS_POLL
        isAttachmentTransfer(method, path) -> RequestBudget.ATTACHMENT_TRANSFER
        else -> RequestBudget.GENERATION
    }
}

/** The per-key budget that governs one request; each budget is a separate token bucket. */
enum class RequestBudget { GENERATION, STATUS_POLL, ATTACHMENT_TRANSFER }

/**
 * Token bucket per bearer key: refilled at [perMinute] tokens a minute, holding at most [burst] tokens. Buckets are kept in
 * a bounded LRU map of [maximumKeys] keys, so an evicted key starts with a full bucket; that only matters beyond
 * [RequestLimits.MAX_BUCKETS] concurrently active keys. The phone master is exempt at the call site (it never uses HTTP).
 */
class RequestRateLimiter(private val perMinute: Int = RequestLimits.PER_KEY_PER_MINUTE,
                         private val burst: Int = perMinute,
                         private val maximumKeys: Int = RequestLimits.MAX_BUCKETS,
                         private val nanoClock: () -> Long = System::nanoTime) {
    private class Bucket(var tokens: Double, var updatedAt: Long)
    private val buckets = object : LinkedHashMap<String, Bucket>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bucket>?): Boolean = size > maximumKeys
    }

    /** Null when the request may proceed; otherwise the whole seconds to wait before one token is available. */
    @Synchronized fun take(key: String): Int? {
        val now = nanoClock()
        val bucket = buckets.getOrPut(key) { Bucket(burst.toDouble(), now) }
        val refilled = (now - bucket.updatedAt) / NANOS_PER_MINUTE * perMinute
        bucket.tokens = minOf(burst.toDouble(), bucket.tokens + refilled)
        bucket.updatedAt = now
        if (bucket.tokens >= 1.0) { bucket.tokens -= 1.0; return null }
        return ceil((1.0 - bucket.tokens) * 60.0 / perMinute).toInt().coerceAtLeast(1)
    }

    @Synchronized internal fun size(): Int = buckets.size

    companion object {
        private const val NANOS_PER_MINUTE = 60_000_000_000.0
        /** For test gateways that issue many sequential requests with one key; production uses the default budget. */
        fun unlimited() = RequestRateLimiter(perMinute = Int.MAX_VALUE)
    }
}
