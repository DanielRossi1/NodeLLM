package nodellm.gateway

import nodellm.core.*

/**
 * identical calls in one model output ran twice in Work. A call identical to an earlier call of the same turn is not run,
 * in chat and Work alike; it is not a failure, and a file change ends a failure streak.
 */
fun main() {
    for (project in listOf<String?>("fixture-project", null)) {
        val label = if (project == null) "chat" else "Work"
        ConversationFixture().use { fixture ->
            var step = 0
            fixture.answer = { _, _ -> if (step++ == 0) "$CODE_RUN_CALL\n$CODE_RUN_CALL" else "Fatto." }
            val run = scheduledRun(fixture, listOf(ChatMessage("user", "Esegui il codice.")), project = project)
            val executed = driveScripted(fixture, run)
            check(executed == 1) { "$label: the duplicate ran (executions $executed)" }
            check(run.transcript.count { it.content == ConversationGuards.DUPLICATE_IN_STEP } == 1) { "$label: no duplicate result" }
            check(run.state == "COMPLETED" && run.output == "Fatto.") { "$label: ${run.state} '${run.output}' ${run.error}" }
        }
    }
    // Identical failing calls in one output: the second one is a duplicate, so the streak does not reach the loop limit.
    ConversationFixture().use { fixture ->
        var step = 0
        fixture.answer = { _, _ -> if (step++ == 0) "$CODE_RUN_CALL\n$CODE_RUN_CALL" else "Non riuscito." }
        val run = scheduledRun(fixture, listOf(ChatMessage("user", "Esegui.")), project = "fixture-project")
        val executed = driveScripted(fixture, run) { _, _ -> ToolExecution("boom", failed = true) }
        check(executed == 1 && run.state == "COMPLETED") { "duplicate failure counted: executions $executed, ${run.state} ${run.error}" }
    }
    // A failure streak restarts after a file change, even when the change did not pass through the streak.
    ConversationFixture().use { fixture ->
        val run = scheduledRun(fixture, listOf(ChatMessage("user", "x")), project = "fixture-project")
        check(ConversationGuards.failureStreak(run, "a", true) == 1) { "first failure" }
        run.progress.lastChange++
        check(ConversationGuards.failureStreak(run, "a", true) == 1) { "a file change did not restart the streak" }
        check(ConversationGuards.failureStreak(run, "a", true) == 2) { "the streak did not count without a change" }
    }
    println("Duplicate call checks passed: an identical call in one turn runs once in chat and Work, duplicates are not failures, and a file change restarts the failure streak")
}
