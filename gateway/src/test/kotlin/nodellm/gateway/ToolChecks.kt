package nodellm.gateway

import nodellm.core.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

fun main() {
    val master = Identity("master", "native", Role.MASTER, setOf("inference:submit"))
    val keys = KeyRegistry()
    val key = keys.issue(master, Channel.NATIVE, "first", setOf("inference:submit"))
    val otherKey = keys.issue(master, Channel.NATIVE, "second", setOf("inference:submit"))
    val first = keys.authenticate(key.secret)!!; val other = keys.authenticate(otherKey.secret)!!
    // Same user, fewer scopes: names must be unique, so the restricted key attaches explicitly to the first user.
    val restrictedKey = keys.issue(master, Channel.NATIVE, "first", setOf("jobs:read"), attachToUser = first.userId)
    val restricted = keys.authenticate(restrictedKey.secret)!!
    val policy = ToolPolicy(); val calls = AtomicInteger(); val entered = CountDownLatch(1); val release = CountDownLatch(1)
    var now = 1000L
    val executor = object : ToolExecutor {
        override fun definitions() = listOf(ToolDefinition("code.run", "JS", true, ""), ToolDefinition("web.search", "Web", false, "Configure provider"))
        override fun execute(tool: String, arguments: Map<String, String>, cancelled: () -> Boolean): ToolExecution {
            calls.incrementAndGet()
            if (arguments["code"] == "block") { entered.countDown(); check(release.await(5, TimeUnit.SECONDS)); check(!cancelled()) }
            return ToolExecution(arguments.getValue("code"))
        }
    }
    ToolBroker(policy, executor, { it == master || keys.active(it) }, { now }).use { broker ->
        val routes = ToolRoutes(broker)
        fun route(identity: Identity, method: String, path: String, body: String = "", native: Boolean = false) =
            routes.handle(identity, native, method, path, "application/json", body.toByteArray())!!
        check(route(first, "POST", "/api/tools/runs", """{"tool":"code.run","arguments":{"language":"javascript","code":"test"}}""").status == 403)
        check(calls.get() == 0)
        check(route(first, "GET", "/api/admin/tool-approvals").status == 403)
        policy.configure(master, Channel.NATIVE, "code.run", Decision.ASK)
        val mutable = mutableMapOf("language" to "javascript", "code" to "approved")
        val pending = broker.submit(first, "code.run", mutable); val id = pending.getValue("id") as String
        mutable["code"] = "tampered"
        check(pending["state"] == "WAITING_APPROVAL" && calls.get() == 0)
        check(broker.result(other, id) == null && !broker.cancel(other, id))
        check(broker.result(restricted, id) == null && !broker.cancel(restricted, id))
        check(runCatching { broker.approve(master, Channel.HTTP, id, true) }.isFailure)
        broker.approve(master, Channel.NATIVE, id, true)
        check(runCatching { broker.approve(master, Channel.NATIVE, id, true) }.isFailure)
        waitFor { broker.result(first, id)?.get("state") == "COMPLETED" }
        val approvedOutput = (broker.result(first, id)?.get("result") as ToolExecution).output
        check(approvedOutput.startsWith("Source: inline code\n") && approvedOutput.endsWith("approved")) { approvedOutput }
        check(calls.get() == 1)
        val denied = broker.submit(first, "code.run", mapOf("language" to "javascript","code" to "deny"))["id"] as String
        broker.approve(master, Channel.NATIVE, denied, false)
        check(broker.result(first, denied)?.get("state") == "CANCELLED" && calls.get() == 1)
        val expired = broker.submit(first, "code.run", mapOf("language" to "javascript","code" to "expired"))["id"] as String
        now += ToolApprovalWindow.DEFAULT_MILLIS + 1
        broker.approve(master, Channel.NATIVE, expired, true)
        check(broker.result(first, expired)?.get("state") == "CANCELLED")
        check(route(first, "POST", "/api/tools/runs", """{"tool":"code.run","arguments":{"language":"javascript","code":2}}""").status == 400)
        check(route(first, "POST", "/api/tools/runs", """{"tool":"web.search","arguments":{"query":"x"}}""").status == 503)
        repeat(4) { broker.submit(other, "code.run", mapOf("language" to "javascript","code" to "queued")) }
        check(runCatching { broker.submit(other, "code.run", mapOf("language" to "javascript","code" to "extra")) }.exceptionOrNull() is QueueFull)
        broker.pending(master, Channel.NATIVE).forEach { broker.cancel(other, it["id"] as String) }
        policy.configure(master, Channel.NATIVE, "code.run", Decision.ALLOW)
        val running = broker.submit(first, "code.run", mapOf("language" to "javascript","code" to "block"))["id"] as String
        check(entered.await(5, TimeUnit.SECONDS))
        val queued = broker.submit(first, "code.run", mapOf("language" to "javascript","code" to "must-not-execute"))["id"] as String
        keys.revoke(master, Channel.NATIVE, key.id); release.countDown()
        check(broker.result(first, running) == null && broker.result(first, queued) == null)
        val marker = broker.submit(other, "code.run", mapOf("language" to "javascript","code" to "marker"))["id"] as String
        waitFor { broker.result(other, marker)?.get("state") == "COMPLETED" }
        check(calls.get() == 3) // Marker runs after revoked work; the queued revoked code never executed.
    }
    val search = SearchResults.parse("""{"web":{"results":[{"title":"<b>Source</b>","url":"https://example.org/","description":"Text"},{"url":"javascript:alert(1)"}]}}""".toByteArray())
    check(search.sources.size == 1 && search.sources[0]["title"] == "Source")
    check(search.metadata["contentTrusted"] == false)
    val privatePath = "/data/user/0/app/files/users/private-id"
    val errorBroker = ToolBroker(ToolPolicy(mapOf("code.run" to Decision.ALLOW)), object : ToolExecutor {
        override fun definitions() = listOf(ToolDefinition("code.run", "JS", true, ""))
        override fun execute(tool: String, arguments: Map<String, String>, cancelled: () -> Boolean): ToolExecution {
            if (arguments.getValue("code") == "private") throw java.io.FileNotFoundException(privatePath)
            throw ToolUnavailable("A safe, deliberate tool message.")
        }
    }, { true })
    errorBroker.use { broker ->
        for ((code, expected) in listOf("private" to "Tool failed.", "safe" to "A safe, deliberate tool message.")) {
            val id = broker.submit(master, "code.run", mapOf("language" to "javascript","code" to code))["id"] as String
            waitFor { broker.result(master, id)?.get("state") == "FAILED" }
            val message = broker.result(master, id)?.get("error") as String
            check(message == expected && privatePath !in message)
        }
    }
    check(java.io.IOException(privatePath).clientMessageOr("Conversation failed.") == "Conversation failed.")
    check(ConversationFailure("Step limit reached.").clientMessageOr("Conversation failed.") == "Step limit reached.")
    println("Tool checks passed: denial, approvals, ownership, limits, revocation, safe failure disclosure, search parsing")
}

private fun waitFor(condition: () -> Boolean) {
    val deadline = System.nanoTime() + 5_000_000_000L
    while (!condition()) { check(System.nanoTime() < deadline); Thread.sleep(5) }
}
