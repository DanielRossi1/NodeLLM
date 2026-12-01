package nodellm.gateway

import nodellm.core.*

private const val RENAME_REQUEST = "Rinomina utils.py in matematica.py."
private const val TESTS_REQUEST = "Aggiungi una funzione somma in tests/test_utils.py ed esegui tutti i test."
private const val EDIT_CALL = "<function name=\"project.edit_file\"><param name=\"path\">tests/test_utils.py</param>" +
    "<param name=\"old_text\">from utils import</param><param name=\"new_text\">from matematica import</param></function>"
private val editModel = ModelTool(ProjectEditTool.NAME, "Edit a file", "path", "File path", more = listOf("old_text" to "Old text", "new_text" to "New text"))
private val moveModel = ModelTool(ProjectMoveTool.NAME, "Move a file", "path", "Source path", more = listOf("to" to "Target path"))
private val codeSchema = CodeRunTool.schema()
internal fun codeCall(code: String) = "<function name=\"code.run\"><param name=\"language\">javascript</param><param name=\"code\">$code</param></function>"

/** Claim gate: closed tools keep their notes, identical renames are unverified, requested tests force code.run once,
 *  and a test count must match the run output. Scripted runs use the same driver as the chat; unit rules call the gate directly. */
fun main() {
    closedToolsKeepNotes()
    requestedTestsForceRun()
    unitRules()
    println("Conversation claim gate checks passed: closed-tool notes, identical rename, requested tests, cancelled run and counts")
}

private fun closedToolsKeepNotes() {
    ConversationFixture().use { fixture ->
        val run = gateRun(fixture, RENAME_REQUEST, closed = true, code = { ToolExecution("5 passed") }) {
            "Il file `matematica.py` è stato rinominato in `matematica.py`."
        }
        check(run.state == "COMPLETED" && fixture.turns.size == 1) { "closed run: state ${run.state} turns ${fixture.turns.size} ${run.error}" }
        check("Not verified: rename source and target are the same path." in run.output) { "closed-tool note: ${run.output}" }
        check("Not executed: rename or move" in run.output) { "closed-tool request note: ${run.output}" }
    }
}

/** Edit, a failing code run, a false "tests passed" answer, one forced code.run correction, a second failing run, then the note. */
private fun requestedTestsForceRun() {
    ConversationFixture().use { fixture ->
        val run = gateRun(fixture, TESTS_REQUEST, code = { args ->
            if (args["code"] == "print(5)") ToolExecution("AssertionError: 1 != 2", failed = true)
            else ToolExecution("AssertionError: 2 != 3", failed = true)
        }) { turn ->
            when (turn) {
                1 -> EDIT_CALL
                2 -> codeCall("print(5)")
                3 -> "Ho aggiunto il test e tutti i test sono passati."
                4 -> codeCall("print(6)")
                else -> "Ho aggiunto il test e tutti i test sono passati."
            }
        }
        check(run.state == "COMPLETED" && fixture.turns.size == 5) { "tests scenario: state ${run.state} turns ${fixture.turns.size} ${run.error}" }
        check(fixture.turns[3].second.structuredGrammar == ToolCallGrammar.compile(ToolProtocols.MINICPM_XML, listOf(codeSchema))) { "correction forces code.run" }
        check(run.transcript.any { it.role == "user" && it.content.startsWith("The change is not done (run tests)") }) { "one shared correction" }
        check("Not verified: tests were not run successfully (last code.run: failed: AssertionError: 2 != 3)." in run.output) { "unverified note: ${run.output}" }
    }
}

internal fun gateRun(fixture: ConversationFixture, request: String, closed: Boolean = false, inherited: RunFacts = RunFacts.EMPTY,
                    code: (Map<String, String>) -> ToolExecution, script: (Int) -> String): ConversationRun {
    var turn = 0
    fixture.answer = { _, _ -> turn++; script(turn) }
    val parameters = GenerationParameters(512, 0.0, approvalMode = "auto_allowed")
    val run = ConversationRun(fixture.first, GenerationRequest(listOf(ChatMessage("user", request)), "fixture", parameters),
        listOf(moveModel, editModel, codeSchema), 10, 5000, project = "fixture-project", inherited = inherited)
    run.toolsClosed = closed
    val nodeTools = listOf(GateNodeTool(ProjectMoveTool.NAME, moveModel), GateNodeTool(ProjectEditTool.NAME, editModel))
    val broker = ToolBroker(ToolPolicy(mapOf(ProjectMoveTool.NAME to Decision.ALLOW, ProjectEditTool.NAME to Decision.ALLOW,
        CodeRunTool.NAME to Decision.ALLOW)), object : ToolExecutor {
        override fun definitions() = listOf(ToolDefinition(CodeRunTool.NAME, CodeRunTool.NAME, true, "Fixture"))
        override fun execute(tool: String, arguments: Map<String, String>, cancelled: () -> Boolean) = code(arguments)
    }, fixture.keys::active, nodeTools = nodeTools)
    ConversationDriver(fixture.jobs, broker, { change -> change(run) }, { true }).run(run)
    return run
}

/** Node tool that only reports success: the broker's own validation and binding still run. */
private class GateNodeTool(name: String, override val schema: ModelTool) : NodeTool {
    override val definition = ToolDefinition(name, name, true, "Fixture")
    override val readOnly = false
    override val bound = setOf("project")
    override fun validate(arguments: Map<String, String>) = require("path" in arguments && "project" in arguments)
    override fun execute(identity: Identity, arguments: Map<String, String>, cancelled: () -> Boolean) = ToolExecution("Done ${arguments["path"]}.")
}

/** A question about how to run tests is not an order to run them; a mixed request with an order still is. */
private fun howToRunAsksOnly() {
    val asks = listOf("Come eseguo i test?", "Come si eseguono i test?", "Spiega come eseguire i test.", "Spiegami come lanciare i test.",
        "How do I run the tests?", "How to run tests in this project?", "How can I execute the tests?")
    for (request in asks) {
        check(WorkKind.TESTS !in ClaimLexicon.wanted(request, "")) { "asks how, not run: $request" }
        check(review(newRun(), request, "Ecco la spiegazione.").forcedTools.isEmpty()) { "no forced code.run: $request" }
    }
    check(WorkKind.TESTS in ClaimLexicon.wanted("Come eseguire i test? Poi esegui tutti i test.", "")) { "mixed request keeps the order" }
    check(WorkKind.TESTS in ClaimLexicon.wanted("Esegui tutti i test.", "")) { "plain order" }
    check(WorkKind.TESTS in ClaimLexicon.wanted("Run the tests.", "")) { "plain English order" }
}

private fun unitRules() {
    val same = review(newRun(), "Ciao", "Il file `matematica.py` è stato rinominato in `matematica.py`.")
    check(same.problem == ConversationFinalGate.Problem.ACTION_NOT_PERFORMED && "Not verified: rename source and target are the same path." in same.notes) { "identical rename" }
    val moved = newRun()
    done(moved, ProjectMoveTool.NAME, move("matematica.py", "matematica.py"))
    check(review(moved, "Ciao", "Ho rinominato matematica.py in matematica.py.").problem == ConversationFinalGate.Problem.ACTION_NOT_PERFORMED) { "identical move is not a rename" }
    check(review(newRun(), "Aggiungi una riga a utils.py.", "Ecco.").problem == ConversationFinalGate.Problem.ACTION_NOT_PERFORMED) { "aggiungi asks for an edit" }
    val noRun = review(newRun(), "Esegui tutti i test.", "Ecco il risultato.")
    check(noRun.problem == ConversationFinalGate.Problem.ACTION_NOT_PERFORMED && noRun.forcedTools == setOf(CodeRunTool.NAME)) { "requested tests force code.run" }
    check(ConversationFinalGate.review(newRun(), setOf(ProjectMoveTool.NAME), "Esegui i test.", "Ecco.", "").problem == ConversationFinalGate.Problem.NONE) { "no code.run offered" }
    howToRunAsksOnly()
    val passed = newRun()
    done(passed, ProjectEditTool.NAME, mapOf("path" to "a.py"))
    done(passed, CodeRunTool.NAME, output = "5 passed in 0.01s")
    check(review(passed, "Esegui i test.", "Fatto, i test passano.").problem == ConversationFinalGate.Problem.NONE) { "requested tests after the change" }
    val cancelled = newRun()
    ConversationProgress.record(cancelled, ToolCall("c", CodeRunTool.NAME, mapOf("code" to "print(1)")), failed = true,
        output = "Tool cancelled, denied or expired", metadata = mapOf("cancelled" to true))
    val cancelledNote = review(cancelled, "Esegui i test.", "Ecco.")
    check("(last code.run: cancelled (denied or expired))." in cancelledNote.notes.single()) { "cancelled is not a failure: ${cancelledNote.notes}" }
    val counted = newRun()
    done(counted, CodeRunTool.NAME, output = "3 passed, 1 failed")
    val mismatch = review(counted, "Ciao", "I test: 4/4 test passati.")
    check(mismatch.problem == ConversationFinalGate.Problem.RUN_NOT_VERIFIED && mismatch.notes.single().contains("differs from the run output (3)")) { "4/4 against 3 passed" }
    check(review(counted, "Ciao", "Tutti i 4 test passati.").problem == ConversationFinalGate.Problem.RUN_NOT_VERIFIED) { "tutti i 4 test" }
    check(review(counted, "Ciao", "3/3 test passati.").problem == ConversationFinalGate.Problem.NONE) { "3/3 matches the output" }
    // "4 test cases" after one executed test is a stated count the run does not support; a matching count stays silent.
    val single = newRun()
    done(single, CodeRunTool.NAME, output = "PASSED TestSomma.test_suma\n1 passed, 0 failed")
    check(ConversationEvidence.countProblems(single.progress, "Ho scritto 4 test case per la somma.") ==
        listOf("Not verified: the answer states 4 tests, but the last run executed 1.")) { "4 test cases against one executed test" }
    check(ConversationEvidence.countProblems(single.progress, "Il test esegue 1 test, che passa.").isEmpty()) { "a matching count is silent" }
    check(ConversationEvidence.countProblems(newRun().progress, "Ho scritto 4 test.").isEmpty()) { "no run output, no count to compare" }
    // A correction asks for a tool: none is asked when the step closed tools or blocked calls (short turns).
    val roomy = ConversationRun(Identity("gate", "native", Role.USER, Scopes.user), GenerationRequest(listOf(ChatMessage("user", "x")), "fixture", GenerationParameters(512, 0.0)), emptyList(), 8, 5000)
    check(!ConversationFinalGate.correctionAllowed(roomy, toolsOpen = false)) { "closed or blocked tools allow no correction" }
    check(ConversationFinalGate.correctionAllowed(roomy, toolsOpen = true)) { "open tools allow a correction" }
}
