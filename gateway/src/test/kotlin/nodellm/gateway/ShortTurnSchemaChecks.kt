package nodellm.gateway

import nodellm.core.*

/**
 * a SHORT turn ("ok") in Work ran edit_file and code.run because the block read the request's tools, which the route
 * removes. The block now reads the step's open tools; this runs through the engine with the schemas path, as the route does.
 */
fun main() {
    ConversationFixture().use { fixture ->
        fixture.answer = { _, _ -> "Eseguo il codice ora.\n$CODE_RUN_CALL" }
        val submitted = fixture.conversations.submit(fixture.first,
            GenerationRequest(listOf(ChatMessage("user", "ok")), "fixture", GenerationParameters(512, 0.0, approvalMode = "auto_allowed")),
            listOf(CodeRunTool.NAME))
        val run = fixture.terminal(submitted["id"] as String)
        check(run.get("state").asString == "COMPLETED") { "state ${run.get("state")}: ${run.get("error")}" }
        check(fixture.executions.get() == 0) { "the refused call ran ${fixture.executions.get()} time(s)" }
        check(fixture.turns.size == 1) { "the SHORT run took ${fixture.turns.size} steps" }
        check(fixture.turns.single().second.tools.any { it.name == CodeRunTool.NAME }) { "the step did not offer the run's tools" }
        check(run.get("output").asString == "Eseguo il codice ora.") { "answer ${run.get("output")}" }
    }
    // The driver-level variant: the request carries no tools, only the schemas, exactly as ConversationRoutes hands them over.
    ConversationFixture().use { fixture ->
        fixture.answer = { _, _ -> CODE_RUN_CALL }
        val run = scheduledRun(fixture, listOf(ChatMessage("user", "ok")), project = "fixture-project")
        check(run.request.parameters.tools.isEmpty() && run.turnWeight == TurnWeight.SHORT) { "fixture shape" }
        val executed = driveScripted(fixture, run)
        check(executed == 0 && run.progress.done.isEmpty()) { "the SHORT call ran" }
        check(run.state == "COMPLETED" && fixture.turns.size == 1) { "state ${run.state}, steps ${fixture.turns.size}: ${run.error}" }
    }
    println("Short turn schema checks passed: a SHORT Work turn refuses a call offered only through the run's schemas, and the run ends after one step")
}
