package nodellm.gateway

import com.google.gson.Gson
import nodellm.core.*
import java.io.File

fun main() {
    check(ToolDenied().clientMessageOr("fallback") == "The master denied this tool.")
    check(QueueFull("private queue detail").clientMessageOr("fallback") == "The queue is full. Try again later.")
    check(ToolProtocolError("Invalid or truncated tool call").clientMessageOr("fallback") == "Invalid or truncated tool call")
    check(UsageLimit("private request detail", UsageLimitReason.PER_REQUEST).clientMessageOr("fallback") == "The per-request token limit was exceeded. Reduce max_tokens.")
    check(UsageLimit("private quota detail", UsageLimitReason.DAILY).clientMessageOr("fallback") == "The daily output-token budget is exhausted. Wait for the quota to reset.")
    check(ContextBudgetExceeded().clientMessageOr("fallback") == "The requested output limit exceeds the loaded model's context.")
    val directory = File("build/conversation-check-store").apply { deleteRecursively(); mkdirs() }
    val store = ConversationStore(directory)
    var completed = ""
    var interrupted = ""
    val original = ConversationFixture(store = store)
    original.use { fixture ->
        completed = fixture.submit()
        val result = fixture.terminal(completed)
        check(result.get("state").asString == "COMPLETED" && result.get("output").asString == "42")
        check(fixture.executions.get() == 1 && fixture.turns.size == 2)
        check(fixture.turns[1].first.last().role == "tool" && fixture.turns[1].first.last().toolCallId != null)
        check(fixture.turns[0].second.maximumTokens == 64 && fixture.turns[1].second.maximumTokens == 54)
        check(result.get("completionTokens").asInt == 20)
        val events = result.getAsJsonArray("events")
        check(events.map { it.asJsonObject.get("seq").asInt } == (1..events.size()).toList())
        check(fixture.conversations.result(fixture.other, completed) == null && !fixture.conversations.cancel(fixture.other, completed))
        check(runCatching { fixture.conversations.previous(fixture.other, completed) }.isFailure)
        val path = "/api/conversations/runs"
        val request = """{"previousRun":"$completed","messages":[{"role":"user","content":"Again?"}],"tools":[],"parameters":{"maximumTokens":32}}"""
        val admitted = fixture.gateway.dispatch("POST", path, "Bearer ${fixture.key.secret}", "application/json", request.toByteArray())
        check(admitted.status == 202)
        val id = JsonInput.objectFrom(admitted.body.toByteArray()).get("id").asString
        check(fixture.terminal(id).get("state").asString == "COMPLETED")
        check(fixture.turns.last().first.any { it.role == "tool" })
        check(fixture.gateway.dispatch("GET", "/api/admin/tool-approvals", "Bearer ${fixture.key.secret}", null).status == 403)
        fixture.policy.configure(fixture.master, Channel.NATIVE, "code.run", Decision.ASK)
        interrupted = fixture.submit()
        awaitConversationCheck { fixture.result(interrupted)?.get("state")?.asString == "WAITING_APPROVAL" }
    }
    ConversationFixture(store = store, previous = original).use { restored ->
        check(restored.result(completed)?.get("state")?.asString == "COMPLETED")
        check(restored.result(interrupted)?.get("state")?.asString == "INTERRUPTED")
        check(restored.executions.get() == 0)
        // Erasing another user's journal must not touch this user's retained runs.
        store.purge(restored.other.userId)
        check(restored.result(completed)?.get("state")?.asString == "COMPLETED")
    }
    ConversationFixture(Decision.ASK).use { fixture ->
        val id = fixture.submit()
        awaitConversationCheck { fixture.result(id)?.get("state")?.asString == "WAITING_APPROVAL" }
        check(fixture.jobs.idle() && fixture.executions.get() == 0)
        // An unrelated client still gets the global model slot during approval.
        val otherJob = fixture.jobs.submit(fixture.other, GenerationRequest(listOf(ChatMessage("user", "Hello")), "fixture", GenerationParameters(16)))
        awaitConversationCheck { fixture.jobs.result(fixture.other, otherJob.id)?.get("state") == JobState.COMPLETED }
        val approval = fixture.broker.pending(fixture.master, Channel.NATIVE).single()["id"] as String
        fixture.broker.approve(fixture.master, Channel.NATIVE, approval, true)
        check(fixture.terminal(id).get("state").asString == "COMPLETED" && fixture.executions.get() == 1)
    }
    ConversationFixture(reserveTokens = true).use { fixture ->
        fixture.execution = { _, _ ->
            val settings = fixture.keys.details(fixture.master, Channel.NATIVE).first { it.first == fixture.first }.second
            fixture.keys.configure(fixture.master, Channel.NATIVE, fixture.key.id, settings.copy(dailyTokenLimit = 20))
            ToolExecution("42")
        }
        val id = fixture.submit(tokens = 64)
        val result = fixture.terminal(id)
        check(result.get("state").asString == "FAILED")
        check(result.get("error").asString == "The daily output-token budget is exhausted. Wait for the quota to reset.")
        check(fixture.executions.get() == 1)
    }
    println("Conversation checks passed: real broker path, requeued model turns, typed transcript, cumulative tokens, ownership, isolated approvals, persistence/restart without replay")
}
