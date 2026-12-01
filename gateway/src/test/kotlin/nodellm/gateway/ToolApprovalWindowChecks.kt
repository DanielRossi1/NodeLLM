package nodellm.gateway

import nodellm.core.*
import java.util.concurrent.atomic.AtomicLong

/** an approval waits the whole window (15 minutes by default), and a call that never ran says so in the words the model reads. */
fun main() {
    check(ToolApprovalWindow.DEFAULT_MILLIS == 15 * 60_000L) { "default window" }
    check(runCatching { ToolApprovalWindow.validated(30_000) }.isFailure && runCatching { ToolApprovalWindow.validated(2 * 3_600_000L) }.isFailure) { "window bounds" }
    val master = Identity("window-master", "native", Role.MASTER, setOf("inference:submit"))
    val policy = ToolPolicy().also { it.configure(master, Channel.NATIVE, "code.run", Decision.ASK) }
    val clock = AtomicLong(1_000L)
    val executor = object : ToolExecutor {
        override fun definitions() = listOf(ToolDefinition("code.run", "JS", true, ""))
        override fun execute(tool: String, arguments: Map<String, String>, cancelled: () -> Boolean) = ToolExecution("ran")
    }
    ToolBroker(policy, executor, { true }, clock::get).use { broker ->
        // Five minutes of waiting, past the old fixed window, still leaves the card answerable.
        val answered = id(broker.submit(master, "code.run", mapOf("language" to "javascript", "code" to "a")))
        clock.addAndGet(5 * 60_000L + 1)
        check(broker.result(master, answered)?.get("state") == "WAITING_APPROVAL") { "still waiting after five minutes" }
        broker.approve(master, Channel.NATIVE, answered, true)
        check(broker.result(master, answered)?.get("state") in setOf("QUEUED", "RUNNING", "COMPLETED")) { "approved after five minutes" }
        // A denial is reported as a denial, not as a generic failure.
        val denied = id(broker.submit(master, "code.run", mapOf("language" to "javascript", "code" to "b")))
        broker.approve(master, Channel.NATIVE, denied, false)
        val deniedView = broker.result(master, denied)!!
        check(deniedView["state"] == "CANCELLED" && "The user denied code.run" in deniedView["error"].toString()) { "denial text: $deniedView" }
        check("Nothing was changed" in deniedView["error"].toString()) { "denial says nothing changed" }
        // Waiting past the window expires the call, and the text says it did not run.
        val expired = id(broker.submit(master, "code.run", mapOf("language" to "javascript", "code" to "c")))
        clock.addAndGet(ToolApprovalWindow.DEFAULT_MILLIS)
        val expiredView = broker.result(master, expired)!!
        check(expiredView["state"] == "CANCELLED" && "No answer within 15 minutes" in expiredView["error"].toString()) { "expiry text: $expiredView" }
    }
    println("Tool approval window checks passed: 15-minute wait, denial and expiry text for the model")
}

private fun id(view: Map<String, Any?>) = view.getValue("id") as String
