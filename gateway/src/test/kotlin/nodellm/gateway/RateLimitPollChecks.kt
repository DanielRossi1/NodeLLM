package nodellm.gateway

import nodellm.core.*

private val owner = Identity("poll-owner", "poll-client", Role.USER, Scopes.user)
private val master = Identity("poll-master", "native", Role.MASTER, Scopes.user)
private const val JOB = "00000000-0000-0000-0000-000000000000"

/** Regression: 400 ms status polls hit the generation budget (60/min) and failed long runs with 429. */
fun main() {
    pollsAreNotCharged()
    creationStillLimited()
    bucketsAreBounded()
    println("Rate limit poll checks passed: 600 status polls per minute, creation still 60, buckets bounded at ${RequestLimits.MAX_BUCKETS}")
}

private fun pollsAreNotCharged() {
    check(RequestLimits.isStatusPoll("GET", "/api/jobs/$JOB") && RequestLimits.isStatusPoll("GET", "/api/conversations/runs/$JOB"))
    check(!RequestLimits.isStatusPoll("DELETE", "/api/jobs/$JOB") && !RequestLimits.isStatusPoll("POST", "/api/jobs/$JOB"))
    check(!RequestLimits.isStatusPoll("GET", "/api/jobs") && !RequestLimits.isStatusPoll("POST", "/api/jobs"))
    val keys = KeyRegistry()
    val secret = keys.issue(master, Channel.NATIVE, "poll-key", Scopes.user).secret
    JobEngine(PriorityScheduler(QueuePolicy()), null).use { engine ->
        val gateway = Gateway(keys, engine)
        repeat(300) { check(gateway.dispatch("GET", "/api/jobs/$JOB", "Bearer $secret", null).status != 429) { "poll $it limited" } }
        repeat(300) { check(gateway.dispatch("GET", "/api/conversations/runs/$JOB", "Bearer $secret", null).status != 429) }
        check(gateway.dispatch("GET", "/api/session", "Bearer $secret", null).status == 200) { "Other reads keep the generation budget" }
        var limited = 0
        repeat(400) { if (gateway.dispatch("GET", "/api/jobs/$JOB", "Bearer $secret", null).status == 429) limited++ }
        check(limited > 0) { "The poll budget is finite" }
    }
}

private fun creationStillLimited() {
    val keys = KeyRegistry()
    val secret = keys.issue(master, Channel.NATIVE, "create-key", Scopes.user).secret
    JobEngine(PriorityScheduler(QueuePolicy()), null).use { engine ->
        val gateway = Gateway(keys, engine)
        repeat(RequestLimits.PER_KEY_PER_MINUTE) { check(gateway.dispatch("POST", "/api/jobs", "Bearer $secret", "application/json", "{}".toByteArray()).status != 429) }
        val limited = gateway.dispatch("POST", "/api/jobs", "Bearer $secret", "application/json", "{}".toByteArray())
        check(limited.status == 429 && limited.headers["Retry-After"] != null) { "Creation must stay limited: ${limited.status}" }
    }
}

private fun bucketsAreBounded() {
    val limiter = RequestRateLimiter(perMinute = 60, maximumKeys = 4) { 0L }
    repeat(10) { limiter.take("key-$it") }
    check(limiter.size() == 4) { "Buckets must stay bounded: ${limiter.size()}" }
    repeat(59) { limiter.take("key-9") }
    check(limiter.take("key-9") != null) { "A recent key keeps its exhausted bucket" }
    check(limiter.take("key-0") == null) { "An evicted key starts with a full bucket" }
    check(RequestRateLimiter.unlimited().take("any") == null)
}
