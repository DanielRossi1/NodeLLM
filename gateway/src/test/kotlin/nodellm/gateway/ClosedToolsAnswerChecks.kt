package nodellm.gateway

import nodellm.core.*

/**
 * after the tools closed, steps that held only calls ended in "kept requesting tools". The sampler now bans call openings
 * for such steps, and a run that still gets only calls answers from its own results instead of failing.
 */
fun main() {
    ConversationFixture().use { fixture ->
        fixture.answer = { _, _ -> "Ecco il risultato.\n$CODE_RUN_CALL" }
        val run = scheduledRun(fixture, listOf(ChatMessage("user", "Crea il file e verifica.")), project = "fixture-project", maximumCalls = 1)
        run.calls = 1
        run.progress.done += DoneAction(ProjectWriteTool.NAME, listOf("matematica.py"), 1)
        run.progress.lastRunError = "AssertionError: 2 != 3"
        val executed = driveScripted(fixture, run)
        check(executed == 0) { "a closed step ran a call" }
        check(run.state == "COMPLETED") { "closed run failed instead of answering: ${run.state} ${run.error}" }
        check(fixture.turns.size == 2) { "the closed run took ${fixture.turns.size} steps, not the two sterile steps" }
        check(fixture.turns.all { it.second.tools.isEmpty() && it.second.callsBlocked }) { "a closed step did not ban call openings" }
        check(run.output.startsWith("Ecco il risultato.")) { "the model's text is missing: ${run.output}" }
        check("Completed in this run: ${ProjectWriteTool.NAME} (matematica.py)." in run.output) { "results missing: ${run.output}" }
        check("The last code run did not succeed: AssertionError: 2 != 3." in run.output) { "failed run missing: ${run.output}" }
        check("The 1-tool-call limit was reached" in run.output) { "refusal reason missing: ${run.output}" }
    }
    // Without any offered tool the sampler is not restricted, and the parameters say so.
    val plain = ConversationParameters.prepare(ConversationRun(ConversationFixture().use { it.first }, GenerationRequest(listOf(ChatMessage("user", "x")), "f", GenerationParameters(64)),
        emptyList(), 8, 5000), 64)
    check(!plain.callsBlocked) { "a run without schemas is restricted" }
    println("Closed tools answer checks passed: closed steps ban call openings, and a run that still gets only calls answers from its results")
}
