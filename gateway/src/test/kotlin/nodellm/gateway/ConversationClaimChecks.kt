package nodellm.gateway

import nodellm.core.*

internal const val REQUEST = "Rinomina utils.py in matematica.py e aggiorna l'import nel test."
private const val EDIT_CALL = "<function name=\"project.edit_file\"><param name=\"path\">tests/test_utils.py</param>" +
    "<param name=\"old_text\">from utils import</param><param name=\"new_text\">from matematica import</param></function>"
private const val MOVE_CALL = "<function name=\"project.move_file\"><param name=\"path\">utils.py</param><param name=\"to\">matematica.py</param></function>"
private const val TEST_CALL = "<function name=\"code.run\"><param name=\"language\">javascript</param><param name=\"code\">print(5)</param></function>"
private val moveModel = ModelTool(ProjectMoveTool.NAME, "Move a file", "path", "Source path", more = listOf("to" to "Target path"))
private val editModel = ModelTool(ProjectEditTool.NAME, "Edit a file", "path", "File path", more = listOf("old_text" to "Old text", "new_text" to "New text"))
internal val offeredTools = setOf(ProjectMoveTool.NAME, ProjectEditTool.NAME, ProjectWriteTool.NAME, ProjectDeleteTool.NAME, CodeRunTool.NAME)
private val identity = Identity("fixture-master", "native", Role.MASTER, setOf("inference:submit", "jobs:read", "jobs:cancel"))

/** Claim against evidence: the requested rename, the file and test claims of final answers, and the one shared correction. */
fun main() {
    unitRules()
    renameScenario()
    println("Conversation claim checks passed: forced rename correction, shared correction budget, paths, test order and counts")
}

/** The case with a scripted model: an edit and a passing run, then "renamed" without project.move_file. */
private fun renameScenario() {
    ConversationFixture().use { fixture ->
        val run = renameRun(fixture) { messages ->
            val tools = messages.count { it.role == "tool" }
            when {
                tools == 0 -> EDIT_CALL
                tools == 1 -> TEST_CALL
                messages.last().role == "user" -> MOVE_CALL
                tools == 2 -> "Ho rinominato utils.py in matematica.py e aggiornato l'import. Il test: 5 passed."
                else -> "Ho rinominato utils.py in matematica.py."
            }
        }
        check(run.state == "COMPLETED" && fixture.turns.size == 5) { "state ${run.state} turns ${fixture.turns.size} ${run.error}" }
        val correction = fixture.turns[3].second
        check(correction.structuredGrammar == ToolCallGrammar.compile(ToolProtocols.MINICPM_XML, listOf(moveModel))) { "correction forced to move" }
        check(correction.thinkingEffort == fixture.turns[0].second.thinkingEffort && correction.reasoningStage == ReasoningStage.FORCED_CALL) { "correction step keeps thinking under the forced-call cap" }
        check(run.progress.done.any { it.tool == ProjectMoveTool.NAME && it.paths == listOf("utils.py", "matematica.py") }) { "real move recorded: ${run.progress.done} ${run.error} ${run.transcript.map { it.role + ":" + it.content.take(120) }}" }
        check("Not executed" !in run.output && "matematica" in run.output) { run.output }
    }
    ConversationFixture().use { fixture ->
        val run = renameRun(fixture) { messages ->
            val tools = messages.count { it.role == "tool" }
            when {
                tools == 0 -> EDIT_CALL
                tools == 1 -> TEST_CALL
                messages.last().role == "user" -> "Non posso farlo."
                else -> "Ho rinominato utils.py in matematica.py e aggiornato l'import."
            }
        }
        check(run.state == "COMPLETED" && fixture.turns.size == 4) { "state ${run.state} turns ${fixture.turns.size}" }
        check("Not executed: rename or move utils.py to matematica.py (no project.move_file succeeded for these paths)." in run.output) { "shared budget then visible note: ${run.output}" }
    }
}

internal fun renameRun(fixture: ConversationFixture, history: List<ChatMessage> = listOf(ChatMessage("user", REQUEST)),
                       script: (List<ChatMessage>) -> String): ConversationRun {
    fixture.answer = { messages, _ -> script(messages) }
    val request = GenerationRequest(history, "fixture", GenerationParameters(512, 0.0, approvalMode = "auto_allowed"))
    val run = ConversationRun(fixture.first, request, listOf(moveModel, editModel, CodeRunTool.schema()), 10, 5000, project = "fixture-project")
    // Fixture node tools for the move and edit of the scenario; the project is bound by the run, as in Work.
    val moveTool = FixtureNodeTool(ProjectMoveTool.NAME, moveModel) { "Moved ${it["path"]} to ${it["to"]}." }
    val editTool = FixtureNodeTool(ProjectEditTool.NAME, editModel) { "Edited ${it["path"]}." }
    val broker = ToolBroker(ToolPolicy(mapOf(ProjectMoveTool.NAME to Decision.ALLOW, ProjectEditTool.NAME to Decision.ALLOW,
        CodeRunTool.NAME to Decision.ALLOW)), object : ToolExecutor {
        override fun definitions() = listOf(ToolDefinition(CodeRunTool.NAME, CodeRunTool.NAME, true, "Fixture"))
        override fun execute(tool: String, arguments: Map<String, String>, cancelled: () -> Boolean) = ToolExecution("5 passed in 0.01s")
    }, fixture.keys::active, nodeTools = listOf(moveTool, editTool))
    ConversationDriver(fixture.jobs, broker, { change -> change(run) }, { true }).run(run)
    return run
}

/** Node tool that only reports its arguments: the broker's own validation and binding still run. */
private class FixtureNodeTool(name: String, override val schema: ModelTool, private val output: (Map<String, String>) -> String) : NodeTool {
    override val definition = ToolDefinition(name, name, true, "Fixture")
    override val readOnly = false
    override val bound = setOf("project")
    override fun validate(arguments: Map<String, String>) = require("path" in arguments && "project" in arguments)
    override fun execute(identity: Identity, arguments: Map<String, String>, cancelled: () -> Boolean) = ToolExecution(output(arguments))
}

internal fun newRun() = ConversationRun(identity, GenerationRequest(listOf(ChatMessage("user", "x")), "fixture", GenerationParameters(64, 0.0)), emptyList(), 8, 5000)

internal fun done(run: ConversationRun, tool: String, arguments: Map<String, String> = emptyMap(), output: String = "") =
    ConversationProgress.record(run, ToolCall("c", tool, arguments), failed = false, output = output)

internal fun move(from: String, to: String) = mapOf("path" to from, "to" to to)

internal fun review(run: ConversationRun, request: String, text: String) = ConversationFinalGate.review(run, offeredTools, request, text, "")

private fun unitRules() {
    val run = newRun()
    done(run, ProjectEditTool.NAME, mapOf("path" to "tests/test_utils.py"))
    done(run, CodeRunTool.NAME, output = "5 passed in 0.01s")
    val before = review(run, REQUEST, "Ho rinominato utils.py in matematica.py. Il test: 5 passed.")
    check(before.problem == ConversationFinalGate.Problem.ACTION_NOT_PERFORMED && before.forcedTools == setOf(ProjectMoveTool.NAME)) { "rename without move" }
    check(before.notes.any { it.startsWith("Not executed") }) { "note for the missing rename" }
    done(run, ProjectMoveTool.NAME, move("utils.py", "matematica.py"))
    check(review(run, REQUEST, "Ho rinominato utils.py in matematica.py.").problem == ConversationFinalGate.Problem.NONE) { "rename passes after a real move" }
    check(review(run, REQUEST, "Ho rinominato utils.py in matematica.py. Test: 5 passed.").problem == ConversationFinalGate.Problem.RUN_NOT_VERIFIED) { "test before the move is stale" }
    val counted = newRun()
    done(counted, CodeRunTool.NAME, output = "3 passed, 0 failed")
    val mismatch = review(counted, "Ciao", "Test: 5 passed.")
    check(mismatch.problem == ConversationFinalGate.Problem.RUN_NOT_VERIFIED && mismatch.notes.single().contains("differs from the run output (3)")) { "count mismatch" }
    check(review(counted, "Ciao", "Test: 3 passed.").problem == ConversationFinalGate.Problem.NONE) { "matching count passes" }
    val stale = newRun()
    done(stale, CodeRunTool.NAME, output = "2 passed")
    done(stale, ProjectEditTool.NAME, mapOf("path" to "a.py"))
    check(review(stale, "Ciao", "Tests passed.").problem == ConversationFinalGate.Problem.RUN_NOT_VERIFIED) { "test claim after a later change" }
    check(review(newRun(), "Spiega utils.py", "Il file utils.py contiene due funzioni.").problem == ConversationFinalGate.Problem.NONE) { "explanation" }
    check(review(newRun(), "Ciao", "Non ho rinominato utils.py.").problem == ConversationFinalGate.Problem.NONE) { "negated claim" }
    check(review(newRun(), "Ciao", "Sposterò utils.py in matematica.py domani.").problem == ConversationFinalGate.Problem.NONE) { "future plan" }
    check(review(newRun(), "Ciao", "Iniziamo con project.move_file.").problem == ConversationFinalGate.Problem.ACTION_NOT_PERFORMED) { "announced tool" }
    val wrong = newRun()
    done(wrong, ProjectMoveTool.NAME, move("a.py", "b.py"))
    check(review(wrong, "Ciao", "Ho rinominato utils.py in matematica.py.").problem == ConversationFinalGate.Problem.ACTION_NOT_PERFORMED) { "move of other paths" }
    val written = newRun()
    done(written, ProjectWriteTool.NAME, mapOf("path" to "docs/notes.md", "content" to "x"))
    check(review(written, "Ciao", "Ho creato docs/notes.md.").problem == ConversationFinalGate.Problem.NONE) { "created file claim" }
    check(review(written, "Ciao", "Ho creato docs/other.md.").problem == ConversationFinalGate.Problem.ACTION_NOT_PERFORMED) { "created other path" }
    check(review(newRun(), "Ciao", "Ho eliminato old.py.").problem == ConversationFinalGate.Problem.ACTION_NOT_PERFORMED) { "deleted claim without delete" }
    check(review(newRun(), "Ciao", "Ho aggiornato la guida.").problem == ConversationFinalGate.Problem.ACTION_NOT_PERFORMED) { "edit claim without any edit" }
}
