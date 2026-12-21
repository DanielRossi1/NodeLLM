package nodellm.gateway

import nodellm.core.*
import java.util.concurrent.CountDownLatch

/**
 * Hunt items 14, 17 and 18. An Error in the driver terminalizes the run (FAILED) instead of leaving it GENERATING; only a broken VM
 * is rethrown. Tool call keys are length-prefixed, so crafted arguments never collide. A full tool lane is a skip the model reads.
 */
fun main() {
    for ((error, rethrown) in listOf(StackOverflowError() to false, AssertionError("fixture") to false, OutOfMemoryError() to true)) {
        ConversationFixture().use { fixture ->
            val run = scheduledRun(fixture, listOf(ChatMessage("user", "x")), project = null)
            var thrown = false
            var escaped: Throwable? = null
            try { ConversationDriver(fixture.jobs, fixture.broker, { change -> if (!thrown) { thrown = true; throw error }; change(run) }, { true }).run(run) }
            catch (failure: Throwable) { escaped = failure }
            check(run.state == "FAILED") { "${error.javaClass.simpleName}: the run stayed ${run.state}" }
            check((escaped != null) == rethrown) { "${error.javaClass.simpleName}: rethrown=$escaped" }
        }
    }
    // Two different calls whose Map.toString() was identical: the second one used to be refused as a duplicate.
    check(CallKey.of("t", mapOf("a" to "1, b=2")) != CallKey.of("t", mapOf("a" to "1", "b" to "2"))) { "crafted arguments collide" }
    ConversationFixture().use { fixture ->
        var step = 0
        val crafted = "<function name=\"code.run\"><param name=\"code\">print(1), language=javascript</param></function>"
        fixture.answer = { _, _ -> if (step++ == 0) "$CODE_RUN_CALL\n$crafted" else "Fatto." }
        val run = scheduledRun(fixture, listOf(ChatMessage("user", "Esegui.")), project = "fixture-project")
        driveScripted(fixture, run)
        check(run.transcript.none { it.content == ConversationGuards.DUPLICATE_IN_STEP }) { "a different call was treated as a duplicate" }
    }
    // The tool lane is full (4 per identity): the call is skipped with a reason and the run still answers.
    ConversationFixture().use { fixture ->
        val release = CountDownLatch(1)
        val broker = ToolBroker(ToolPolicy(mapOf(CodeRunTool.NAME to Decision.ALLOW)), object : ToolExecutor {
            override fun definitions() = listOf(ToolDefinition(CodeRunTool.NAME, CodeRunTool.NAME, true, "Fixture"))
            override fun execute(tool: String, arguments: Map<String, String>, cancelled: () -> Boolean): ToolExecution { release.await(); return ToolExecution("1") }
        }, fixture.keys::active)
        try {
            repeat(4) { broker.submit(fixture.first, CodeRunTool.NAME, mapOf("language" to "javascript", "code" to "print(${it + 2})"), "auto_allowed", emptySet(), null) }
            var step = 0
            fixture.answer = { _, _ -> if (step++ == 0) CODE_RUN_CALL else "Fatto." }
            val run = scheduledRun(fixture, listOf(ChatMessage("user", "Esegui.")), project = null)
            ConversationDriver(fixture.jobs, broker, { change -> change(run) }, { true }).run(run)
            check(run.state == "COMPLETED") { "a full tool lane failed the run: ${run.state} ${run.error}" }
            check(run.transcript.any { it.role == "tool" && it.content.contains("tool queue is full") }) { "the model was not told why the call did not run" }
        } finally { release.countDown(); broker.close() }
    }
    // Regression: a call skipped for a full lane was remembered as made, so the model's identical retry was refused as "Repeated call" and the tools closed.
    ConversationFixture().use { fixture ->
        val release = CountDownLatch(1)
        val broker = ToolBroker(ToolPolicy(mapOf(CodeRunTool.NAME to Decision.ALLOW)), object : ToolExecutor {
            override fun definitions() = listOf(ToolDefinition(CodeRunTool.NAME, CodeRunTool.NAME, true, "Fixture"))
            override fun execute(tool: String, arguments: Map<String, String>, cancelled: () -> Boolean): ToolExecution { release.await(); return ToolExecution("1") }
        }, fixture.keys::active)
        try {
            repeat(4) { broker.submit(fixture.first, CodeRunTool.NAME, mapOf("language" to "javascript", "code" to "print(${it + 2})"), "auto_allowed", emptySet(), null) }
            var step = 0
            fixture.answer = { _, _ -> if (step++ < 2) CODE_RUN_CALL else "Fatto." }
            val run = scheduledRun(fixture, listOf(ChatMessage("user", "Esegui.")), project = null)
            ConversationDriver(fixture.jobs, broker, { change -> change(run) }, { true }).run(run)
            check(run.state == "COMPLETED") { "${run.state} ${run.error}" }
            check(run.transcript.count { it.role == "tool" && it.content.contains("tool queue is full") } == 2) { "the identical retry is skipped again for the full lane, not judged a repeat" }
            check(run.transcript.none { it.role == "tool" && it.content.contains("Not executed again") } && !run.toolsClosed && run.duplicateCalls.isEmpty()) { "a skipped call is not remembered as made" }
        } finally { release.countDown(); broker.close() }
    }
    println("Driver throwable checks passed: Errors terminalize the run, call keys cannot collide, a full tool lane is a skip")
}
