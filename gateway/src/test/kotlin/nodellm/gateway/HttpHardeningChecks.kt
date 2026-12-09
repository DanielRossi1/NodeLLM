package nodellm.gateway

import nodellm.core.*
import java.io.File

private val master = Identity("hardening-master", "native", Role.MASTER, Scopes.user)

/** Regression checks for deep JSON, the per-key request budget and abandoned upload sessions (security audit S2). */
fun main() {
    jsonDepthChecks()
    rateLimitChecks()
    uploadExpiryChecks()
    println("HTTP hardening checks passed: JSON depth before parsing, per-key 429 with Retry-After, upload-session expiry")
}

/** Runs [block] on a thread with a 256 KiB stack: a recursive parser would overflow here, an iterative scan does not. */
private fun onSmallStack(block: () -> Unit) {
    var failure: Throwable? = null
    val thread = Thread(null, { failure = runCatching(block).exceptionOrNull() }, "small-stack-json", 256L * 1024)
    thread.start(); thread.join()
    failure?.let { throw it }
}

private fun jsonDepthChecks() {
    JsonDepth.enforce("[".repeat(JsonDepth.MAXIMUM).toByteArray())
    check(runCatching { JsonDepth.enforce("[".repeat(JsonDepth.MAXIMUM + 1).toByteArray()) }.exceptionOrNull() is IllegalArgumentException)
    val inString = "{\"text\":\"" + "[".repeat(5_000) + "\\\"{[" + "\"}"
    JsonDepth.enforce(inString.toByteArray())
    onSmallStack {
        check(runCatching { JsonInput.objectFrom("[".repeat(50_000).toByteArray()) }.exceptionOrNull() is IllegalArgumentException)
        check(JsonInput.objectFrom(inString.toByteArray()).has("text"))
    }
    val keys = KeyRegistry()
    val secret = keys.issue(master, Channel.NATIVE, "depth-owner", Scopes.user).secret
    JobEngine(PriorityScheduler(QueuePolicy()), null).use { engine ->
        val gateway = Gateway(keys, engine)
        val deep = "{\"messages\":" + "[".repeat(40_000) + "]".repeat(40_000) + "}"
        onSmallStack {
            val reply = gateway.dispatch("POST", "/api/jobs", "Bearer $secret", "application/json", deep.toByteArray())
            check(reply.status == 400 && reply.body.contains("JSON_TOO_DEEP")) { reply.body }
        }
    }
}

private fun rateLimitChecks() {
    var now = 0L
    val limiter = RequestRateLimiter(perMinute = 60) { now }
    repeat(60) { check(limiter.take("key-a") == null) }
    check(limiter.take("key-a") == 1) { "exhausted bucket must advise one second" }
    check(limiter.take("key-b") == null) { "one key must not consume another key's budget" }
    now += 1_000_000_000L
    check(limiter.take("key-a") == null) { "one second must refill one token" }

    val keys = KeyRegistry()
    val secret = keys.issue(master, Channel.NATIVE, "rate-owner", Scopes.user).secret
    val other = keys.issue(master, Channel.NATIVE, "rate-other", Scopes.user).secret
    JobEngine(PriorityScheduler(QueuePolicy()), null).use { engine ->
        val gateway = Gateway(keys, engine)
        repeat(RequestLimits.PER_KEY_PER_MINUTE) { check(gateway.dispatch("GET", "/api/session", "Bearer $secret", null).status == 200) }
        val limited = gateway.dispatch("GET", "/api/session", "Bearer $secret", null)
        check(limited.status == 429 && limited.body.contains("RATE_LIMITED")) { limited.body }
        check((limited.headers["Retry-After"]?.toIntOrNull() ?: 0) >= 1) { "Retry-After missing: ${limited.headers}" }
        check(gateway.dispatch("GET", "/api/session", "Bearer $other", null).status == 200) { "a second key was limited" }
        check(gateway.dispatch("GET", "/api/session", "Bearer invalid", null).status == 401) { "invalid key must stay 401" }
    }
}

private fun uploadExpiryChecks() {
    val root = File(System.getProperty("java.io.tmpdir"), "attachment-expiry-checks").apply { deleteRecursively(); mkdirs() }
    try {
        var now = 1_000L; var wall = 1_000_000L
        val store = AttachmentStore(root, AttachmentLimits(uploadMillis = 1_000), clock = { wall }, ticks = { now })
        val abandoned = store.create("expiry-user", "a.txt", 10, null)
        // Regression: a wall-clock jump forward must not expire a live upload, and one backward must not keep an abandoned one.
        wall += 86_400_000L; check(store.append("expiry-user", abandoned.id, 0, ByteArray(5)).received == 5L) { "a wall-clock jump expired a live upload" }
        wall -= 172_800_000L
        now += 1_500
        val fresh = store.create("expiry-user", "b.txt", 10, null)
        check(store.get("expiry-user", abandoned.id) == null) { "an abandoned upload is still counted" }
        check(store.list("expiry-user").map { it.id } == listOf(fresh.id))
        check(store.original("expiry-user", abandoned.id).parentFile.exists().not()) { "expired bytes were not removed" }
        check(runCatching { store.append("expiry-user", abandoned.id, 0, ByteArray(10)) }.exceptionOrNull() is NoSuchElementException)
        check(store.append("expiry-user", fresh.id, 0, ByteArray(10)).received == 10L) { "a live upload was expired" }
    } finally { root.deleteRecursively() }
}
