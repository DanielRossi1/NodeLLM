package nodellm.gateway

import nodellm.core.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

fun main() {
    ConversationFixture().use { fixture ->
        val call = "<function name='code.run'><param name='language'>javascript</param><param name='code'>print(42)</param></function>"
        fixture.answer = { _, _ -> call }
        val id = fixture.submit()
        // The repeat closes the tools; the closed step still asks for the call, so the run answers from its one result.
        val run = fixture.terminal(id)
        check(run.get("state").asString == "COMPLETED" && "Completed in this run: code.run" in run.get("output").asString) { run.toString() }
        check(fixture.executions.get() == 1) // Repeated model call never re-executes.
    }
    ConversationFixture().use { fixture ->
        fixture.answer = { _, _ -> "<function name='unknown.execute'><param name='code'>print(42)</param></function>" }
        check(fixture.terminal(fixture.submit()).get("state").asString == "FAILED" && fixture.executions.get() == 0)
    }
    ConversationFixture().use { fixture ->
        check(fixture.terminal(fixture.submit(tokens = 10)).get("state").asString == "FAILED" && fixture.executions.get() == 0)
    }
    // the run budget pauses while the master decides; a 100 ms budget does not cancel a pending approval.
    ConversationFixture(Decision.ASK, timeout = 100).use { fixture ->
        val id = fixture.submit()
        awaitConversationCheck { fixture.broker.pending(fixture.master, Channel.NATIVE).isNotEmpty() }
        Thread.sleep(300)
        check(fixture.result(id)?.get("state")?.asString !in ConversationRun.terminalStates) { "approval wait consumed the run budget" }
        val call = fixture.broker.pending(fixture.master, Channel.NATIVE).single()["id"] as String
        fixture.broker.approve(fixture.master, Channel.NATIVE, call, false)
        fixture.terminal(id)
        check(fixture.executions.get() == 0) { "a denied call must not execute" }
        awaitConversationCheck { fixture.broker.pending(fixture.master, Channel.NATIVE).isEmpty() }
    }
    ConversationFixture(Decision.ASK).use { fixture ->
        val id = fixture.submit()
        awaitConversationCheck { fixture.result(id)?.get("state")?.asString == "WAITING_APPROVAL" }
        check(fixture.conversations.cancel(fixture.first, id))
        check(fixture.terminal(id).get("state").asString == "CANCELLED" && fixture.executions.get() == 0)
        awaitConversationCheck { fixture.broker.pending(fixture.master, Channel.NATIVE).isEmpty() }
    }
    ConversationFixture(Decision.ASK).use { fixture ->
        val id = fixture.submit()
        awaitConversationCheck { fixture.result(id)?.get("state")?.asString == "WAITING_APPROVAL" }
        fixture.keys.revoke(fixture.master, Channel.NATIVE, fixture.key.id)
        awaitConversationCheck { fixture.broker.pending(fixture.master, Channel.NATIVE).isEmpty() }
        check(fixture.conversations.result(fixture.first, id) == null && fixture.executions.get() == 0)
    }
    ConversationFixture().use { fixture ->
        val entered = CountDownLatch(1); val stopped = CountDownLatch(1)
        fixture.execution = { _, cancelled ->
            entered.countDown()
            while (!cancelled()) Thread.sleep(5)
            stopped.countDown(); ToolExecution("cancelled", true)
        }
        val id = fixture.submit()
        check(entered.await(5, TimeUnit.SECONDS))
        fixture.conversations.cancel(fixture.first, id)
        check(stopped.await(5, TimeUnit.SECONDS))
        check(fixture.terminal(id).get("state").asString == "CANCELLED" && fixture.turns.size == 1)
    }
    ConversationFixture(Decision.ASK).use { fixture ->
        repeat(4) { fixture.submit() }
        check(runCatching { fixture.submit() }.exceptionOrNull() is QueueFull)
    }
    println("Conversation limit checks passed: duplicate/unknown calls, exhausted tokens, wall timeout, queued/running cancellation, revocation and admission bounds")
}
