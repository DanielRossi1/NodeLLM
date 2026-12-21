package nodellm.gateway

import com.google.gson.JsonParser
import nodellm.core.*
import java.util.concurrent.CopyOnWriteArrayList

private const val BODY = """{"model":"test","messages":[{"role":"user","content":"hi"}],"max_tokens":8}"""

/** One low-priority key cannot take every completion slot (it holds at most two); other keys still reach the queue. A client cannot raise its own limits above the master's. */
fun main() {
    CompletionFixture(pause = true).use { f ->
        val other = f.keys.issue(f.master, Channel.NATIVE, "second", setOf("inference:submit", "jobs:read", "jobs:cancel"),
            ClientSettings(priority = PriorityLevel.HIGH.weight))
        val replies = CopyOnWriteArrayList<Reply>()
        val holders = (1..2).map { Thread { replies += f.request(BODY, streaming = false) }.apply { start() } }
        waitFor("two held completions") { f.engine.scheduler.list(f.identity).size == 2 }
        val refused = f.request(BODY, streaming = false)
        check(refused.status == 429 && JsonParser.parseString(refused.body).asJsonObject.get("code").asString == "COMPLETION_CONNECTION_LIMIT" &&
            refused.headers["Retry-After"] != null) { "third request of one key: ${refused.status} ${refused.body}" }
        val high = Thread { replies += f.request(BODY, other.secret, streaming = false) }.apply { start() }
        waitFor("the other key reached the queue") { f.engine.scheduler.adminList(f.master, Channel.NATIVE).size == 3 }
        f.release.countDown()
        (holders + high).forEach { it.join(20_000) }
        check(replies.size == 3 && replies.all { it.status == 200 }) { replies.map { it.status } }

        // PATCH /api/me/limits: lowering works, raising above what the master set is refused.
        fun patch(body: String) = f.gateway.dispatch("PATCH", "/api/me/limits", "Bearer ${f.key.secret}", "application/json", body.toByteArray())
        val own = f.keys.ownLimits(f.identity)!!
        check(patch("""{"maximumTokens":${own.first},"dailyTokenLimit":${own.second}}""").status == 200)
        check(patch("""{"maximumTokens":${own.first + 1},"dailyTokenLimit":${own.second}}""").status == 400) { "cannot exceed the master's per-request cap" }
        check(patch("""{"maximumTokens":${own.first},"dailyTokenLimit":${own.second + 1}}""").status == 400) { "cannot exceed the master's daily cap" }
        check(patch("""{"maximumTokens":1,"dailyTokenLimit":${own.second}}""").status == 200)
    }
    println("Per-key concurrency checks passed: per-key completion cap with Retry-After, other keys unaffected, own limits bounded by the master")
}
