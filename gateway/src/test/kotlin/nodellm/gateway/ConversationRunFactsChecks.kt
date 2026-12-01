package nodellm.gateway

import com.google.gson.Gson
import com.google.gson.JsonParser
import nodellm.core.*

private const val EDIT_REQUEST = "Modifica tests/test_utils.py ed esegui tutti i test."
private const val RECAP = "Ciao! Gli test sono passati con successo. Ho modificato `tests/test_utils.py`. Eseguito i test: 2 passed, 0 failed."
private const val EDIT_CALL_TEST_RUN = "<function name=\"project.edit_file\"><param name=\"path\">tests/test_utils.py</param>" +
    "<param name=\"old_text\">from utils import</param><param name=\"new_text\">from matematica import</param></function>"
private const val CONTRADICTED = "[Contradicted by the note below]"

/** a continuation ("grazie") of a run that changed files and ran tests. A recap of true facts gets no note; a recap of a failed
 *  last run or of a missing file does; a run without earlier facts keeps the old "Not verified" rules. */
fun main() {
    recapOfTrueFactsIsSilent()
    unitRules()
    println("Conversation run facts checks passed: recap of earlier work, failed last run, missing file, facts cap and damaged journal")
}

/** The facts as the journal stores them: written to JSON and read back, so the check covers the stored form too. */
private fun stored(run: ConversationRun): RunFacts =
    RunFacts.parse(JsonParser.parseString(Gson().toJson(RunFacts.of(run.progress).toJson())).asJsonObject)

private fun continuation(facts: RunFacts) = newRun().also { it.progress.inherit(facts) }

private fun recapOfTrueFactsIsSilent() {
    ConversationFixture().use { fixture ->
        val first = gateRun(fixture, EDIT_REQUEST, code = { ToolExecution("2 passed in 0.01s") }) { turn ->
            when (turn) {
                1 -> EDIT_CALL_TEST_RUN
                2 -> codeCall("print(5)")
                else -> "Ho modificato tests/test_utils.py. Eseguito i test: 2 passed, 0 failed."
            }
        }
        check(first.state == "COMPLETED" && fixture.turns.size == 3) { "first run: ${first.state} turns ${fixture.turns.size} ${first.error}" }
        // Tools closed, as for a SHORT turn: the recap is judged, and nothing is re-executed or corrected.
        val second = gateRun(fixture, "grazie", closed = true, inherited = stored(first), code = { ToolExecution("unused") }) { RECAP }
        check(second.state == "COMPLETED" && fixture.turns.size == 4) { "recap: ${second.state} turns ${fixture.turns.size} ${second.error}" }
        check("Not executed" !in second.output && "Not verified" !in second.output && CONTRADICTED !in second.output) { "true recap got notes: ${second.output}" }
        check("Eseguito i test: 2 passed" in second.output) { "recap text kept: ${second.output}" }
    }
}

private fun unitRules() {
    val earlier = newRun()
    done(earlier, ProjectWriteTool.NAME, mapOf("path" to "utils.py"))
    done(earlier, ProjectWriteTool.NAME, mapOf("path" to "tests/test_somma.py"))
    done(earlier, CodeRunTool.NAME, output = "2 passed in 0.01s")
    val facts = stored(earlier)
    val recap = "Creato `utils.py` con la funzione somma.\n\nCreato `tests/test_somma.py`.\n\nEseguito i test: 2 passed, 0 failed."
    val silent = review(continuation(facts), "grazie", recap)
    check(silent.problem == ConversationFinalGate.Problem.NONE && silent.notes.isEmpty()) { "true recap: ${silent.notes}" }
    // The last code run failed after the passing one: a recap that says the tests passed is contradicted.
    val broken = newRun()
    done(broken, ProjectWriteTool.NAME, mapOf("path" to "utils.py"))
    done(broken, CodeRunTool.NAME, output = "2 passed in 0.01s")
    ConversationProgress.record(broken, ToolCall("c", CodeRunTool.NAME, mapOf("code" to "x")), failed = true, output = "AssertionError: 2 != 3")
    val failed = review(continuation(stored(broken)), "grazie", "Gli test sono passati con successo.")
    check(failed.problem == ConversationFinalGate.Problem.RUN_NOT_VERIFIED &&
        failed.notes == listOf("Not verified: the last code run did not succeed (failed: AssertionError: 2 != 3).")) { "failed last run: ${failed.notes}" }
    // A file the recap names is gone from the final project: the sentence is marked.
    val missing = ConversationFinalGate.review(continuation(facts), offeredTools, "grazie", "Creato `utils.py` con la funzione somma.", "") {
        setOf("tests/test_somma.py") }
    check(missing.notes == listOf("Not verified: utils.py is not in the final project.") &&
        ConversationFinalGate.mark("Creato `utils.py` con la funzione somma.", missing).endsWith(CONTRADICTED)) { "missing file: ${missing.notes}" }
    // Without any earlier or own evidence the old rule stays: the claim is not executed.
    val none = review(newRun(), "grazie", "Creato `utils.py`.")
    check(none.notes == listOf("Not executed: create or write utils.py.")) { "no evidence: ${none.notes}" }
    val twoRuns = newRun()
    done(twoRuns, CodeRunTool.NAME, output = "1 passed")
    done(twoRuns, ProjectWriteTool.NAME, mapOf("path" to "a.py"))
    done(twoRuns, CodeRunTool.NAME, output = "3 passed")
    check(RunFacts.of(twoRuns.progress).actions.map { it.output } == listOf("", "", "3 passed")) { "only the last code output is kept" }
    val capped = newRun()
    repeat(RunFacts.MAXIMUM_ACTIONS + 6) { done(capped, ProjectWriteTool.NAME, mapOf("path" to "f$it.py")) }
    check(RunFacts.of(capped.progress).actions.size == RunFacts.MAXIMUM_ACTIONS) { "actions are capped" }
    check(RunFacts.parse(null) == RunFacts.EMPTY && RunFacts.parse(JsonParser.parseString("{\"actions\":\"broken\"}").asJsonObject) == RunFacts.EMPTY) {
        "damaged or absent facts give none" }
}
