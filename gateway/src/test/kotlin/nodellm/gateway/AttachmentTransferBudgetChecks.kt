package nodellm.gateway

import nodellm.core.*

private val master = Identity("transfer-master", "native", Role.MASTER, Scopes.user)
private const val MISSING = "00000000-0000-0000-0000-000000000000"

/** Regression (ATTACK-host F6): a 16 MiB upload needs about 340 chunks, which the 60/min generation budget refused. */
fun main() {
    chunksAreNotThrottledWithCreation()
    transferBudgetIsFinite()
    println("Attachment transfer budget checks passed: 340 chunks in one minute accepted, creation still 60/min, transfers capped at burst ${RequestLimits.ATTACHMENT_BURST}")
}

private fun chunksAreNotThrottledWithCreation() {
    val keys = KeyRegistry()
    val secret = keys.issue(master, Channel.NATIVE, "chunk-owner", Scopes.user).secret
    JobEngine(PriorityScheduler(QueuePolicy()), null).use { engine ->
        val gateway = Gateway(keys, engine)
        val chunk = """{"base64":"AA=="}""".toByteArray()
        repeat(340) { index ->
            val reply = gateway.dispatch("PUT", "/api/attachments/$MISSING/content/$index", "Bearer $secret", "application/json", chunk)
            check(reply.status != 429) { "chunk $index was throttled: ${reply.body}" }
        }
        check(gateway.dispatch("POST", "/api/attachments", "Bearer $secret", "application/json", "{}".toByteArray()).status != 429) {
            "chunks must not consume the session creation budget"
        }
    }
}

private fun transferBudgetIsFinite() {
    val keys = KeyRegistry()
    val secret = keys.issue(master, Channel.NATIVE, "chunk-limited", Scopes.user).secret
    val frozen = RequestRateLimiter(RequestLimits.ATTACHMENT_PER_KEY_PER_MINUTE, RequestLimits.ATTACHMENT_BURST) { 0L }
    JobEngine(PriorityScheduler(QueuePolicy()), null).use { engine ->
        val gateway = Gateway(keys, engine, attachmentTransfers = frozen)
        val chunk = """{"base64":"AA=="}""".toByteArray()
        repeat(RequestLimits.ATTACHMENT_BURST) { index ->
            check(gateway.dispatch("PUT", "/api/attachments/$MISSING/content/$index", "Bearer $secret", "application/json", chunk).status != 429)
        }
        val limited = gateway.dispatch("PUT", "/api/attachments/$MISSING/content/0", "Bearer $secret", "application/json", chunk)
        check(limited.status == 429 && (limited.headers["Retry-After"]?.toIntOrNull() ?: 0) >= 1) { "transfers must stay finite: ${limited.status}" }
    }
}
