package nodellm.gateway

import nodellm.core.Identity
import nodellm.core.Role

/**
 * Stores correlation metadata only, never prompts, model output, credentials or permission grants.
 * [perOwner] caps the receipts of one client userId, so one client cannot fill the shared [clients] pool.
 * A client's receipt is evicted once its job is read by ID; a rejected one stays readable until its capacity is needed.
 * The phone master is never refused: at its cap it
 * evicts read receipts first, then the oldest settled ones. An evicted request ID stays a duplicate until its TTL
 * (a bounded tombstone set that counts toward no cap), so an eviction never allows a second dispatch.
 */
internal class AdmissionReceipts(private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
                                 private val ttl: Long = 3_600_000, private val perOwner: Int = 64,
                                 private val clients: Int = 2048, private val masters: Int = 256, private val tombstones: Int = 8192,
                                 /** A dispatch that never settled (its thread died between reserve and settle) is dropped after this long. */
                                 private val pendingTtl: Long = 600_000) {
    private data class Entry(val owner: String, val endpoint: String, val master: Boolean, val expires: Long,
                             var state: String = "PENDING", var id: String? = null, var rejection: Reply? = null,
                             var used: Boolean = false)
    private val entries = linkedMapOf<Pair<String,String>, Entry>()
    /** Evicted request IDs, with the time their duplicate refusal ends. */
    private val spent = linkedMapOf<Pair<String,String>, Long>()
    init { require(ttl > 0 && pendingTtl > 0 && perOwner > 0 && clients > 0 && masters > 0 && tombstones > 0) }
    @Synchronized fun reserve(identity: Identity, token: String, endpoint: String): Reply? {
        prune()
        val key = identity.userId to token
        if (key in entries || key in spent)
            return Reply.error(409, "ADMISSION_USED", "Request ID already used. Look up its admission receipt; do not submit it again.")
        val master = identity.role == Role.MASTER
        if (master) {
            while (entries.values.count { it.master } >= masters && evictSettledMaster()) { }
        } else {
            // Rejected receipts carry no correlation, so they make room first; admitted, unread ones never do.
            while (clientFull(identity.userId) && evictRejectedClient(identity.userId)) { }
            if (clientFull(identity.userId))
                return Reply.error(429, "ADMISSION_CAPACITY", "Admission receipt limit reached. Wait for receipts to expire before starting a new request.")
        }
        entries[key] = Entry(identity.userId, endpoint, master, clock()+ttl)
        return null
    }
    @Synchronized fun settle(identity: Identity, token: String, response: Reply) {
        val key = identity.userId to token
        val entry = entries.getValue(key)
        if (response.status == 202) {
            val data = JsonInput.objectFrom(response.body.toByteArray())
            val id = data.get("id").asString
            require(java.util.UUID.fromString(id).toString() == id)
            entry.id = id; entry.state = "ADMITTED"
        } else {
            val error = runCatching { JsonInput.objectFrom(response.body.toByteArray()) }.getOrNull()
            entry.rejection = Reply.error(response.status, error?.get("code")?.asString ?: "ADMISSION_REJECTED",
                error?.get("message")?.asString?.take(1024) ?: "The request was rejected.")
            entry.state = "REJECTED"
        }
    }
    /** The owner asked for this job/run by ID: a client's receipt is evicted, the master's is marked as read first to go. */
    @Synchronized fun observed(identity: Identity, id: String) {
        entries.filter { it.value.owner == identity.userId && it.value.id == id }.keys.toList().forEach { key ->
            val entry = entries.getValue(key)
            if (entry.master) entry.used = true else evict(key)
        }
    }
    @Synchronized fun unknown(identity: Identity, token: String) { entries[identity.userId to token]?.state = "UNKNOWN" }
    @Synchronized fun read(identity: Identity, token: String): Reply {
        prune()
        val entry = entries[identity.userId to token] ?: return Reply.error(404, "ADMISSION_NOT_FOUND",
            "Admission cannot be confirmed. It may be pending, expired or lost after restart. Do not resend automatically.")
        return Reply.json(if (entry.state == "PENDING") 202 else 200, mapOf("requestId" to token, "state" to entry.state,
            "endpoint" to entry.endpoint, "id" to entry.id, "rejection" to entry.rejection?.let {
                mapOf("status" to it.status, "error" to JsonInput.objectFrom(it.body.toByteArray()))
            }))
    }
    private fun clientFull(owner: String): Boolean = entries.values.count { it.owner == owner && !it.master } >= perOwner ||
        entries.values.count { !it.master } >= clients
    /** The owner's own rejected receipt goes first, then anyone's; the oldest of each. */
    private fun evictRejectedClient(owner: String): Boolean {
        val key = entries.entries.firstOrNull { !it.value.master && it.value.owner == owner && it.value.state == "REJECTED" }?.key
            ?: entries.entries.firstOrNull { !it.value.master && it.value.state == "REJECTED" }?.key ?: return false
        evict(key); return true
    }
    /** Oldest read master receipt first, then the oldest settled one. Pending and unknown outcomes are never dropped. */
    private fun evictSettledMaster(): Boolean {
        val key = entries.entries.firstOrNull { it.value.master && it.value.used }?.key
            ?: entries.entries.firstOrNull { it.value.master && (it.value.state == "ADMITTED" || it.value.state == "REJECTED") }?.key
            ?: return false
        evict(key); return true
    }
    private fun evict(key: Pair<String, String>) {
        val entry = entries.remove(key) ?: return
        spent[key] = entry.expires
        while (spent.size > tombstones) spent.remove(spent.keys.first())
    }
    private fun prune() {
        entries.entries.removeAll { it.value.state != "PENDING" && clock() >= it.value.expires }
        // A stale PENDING becomes a tombstone: its request ID stays a duplicate, so the dead dispatch can never be repeated.
        entries.filter { it.value.state == "PENDING" && clock() >= it.value.expires - ttl + pendingTtl }.keys.forEach(::evict)
        spent.entries.removeAll { clock() >= it.value }
    }
}
