package nodellm.gateway

import nodellm.core.*

private const val FIRST = "Rinomina utils.py in matematica.py."
private const val REDO = "Rifai la rinomina."
private const val WRONG = "<function name=\"project.move_file\"><param name=\"path\">matematica.py</param><param name=\"to\">utils.py</param></function>"
private const val RIGHT = "<function name=\"project.move_file\"><param name=\"path\">utils.py</param><param name=\"to\">matematica.py</param></function>"
private val identity = Identity("fixture-master", "native", Role.MASTER, setOf("inference:submit", "jobs:read", "jobs:cancel"))
private val history = listOf(ChatMessage("user", FIRST), ChatMessage("assistant", "Fatto."), ChatMessage("user", REDO))
private val utilsToMatematica = "utils.py" to "matematica.py"

/** A requested rename is satisfied only by a move of its own source and target, also when the request is a redo of an earlier one. */
fun main() {
    pairsAreRead()
    redoTakesTheEarlierPair()
    directionIsChecked()
    wrongDirectionIsCorrected()
    wrongDirectionTwiceIsNoted()
    correctionsAreNotRequests()
    println("Rename request checks passed: requested pair, redo from the earlier request, direction check, correction and note, " +
        "internal corrections are not requests")
}

private fun pairsAreRead() {
    check(RenameRequest.pair(FIRST) == utilsToMatematica) { "italian in" }
    check(RenameRequest.pair("Da utils.py a src/matematica.py, grazie.") == ("utils.py" to "src/matematica.py")) { "da a" }
    check(RenameRequest.pair("Rename `utils.py` to matematica.py") == utilsToMatematica) { "english to with backticks" }
    check(RenameRequest.pair("Sposta lo script.") == null) { "no pair" }
    check(RenameRequest.pair("Riassumi utils.py e matematica.py") == null) { "two paths without a connective" }
}

private fun redoTakesTheEarlierPair() {
    check(RenameRequest.requested(REDO, listOf(FIRST, "Fatto.")) == utilsToMatematica) { "redo takes the earlier pair" }
    check(RenameRequest.requested(REDO, emptyList()) == null) { "redo without an earlier request" }
    check(RenameRequest.requested("Riassumi utils.py.", listOf(FIRST)) == null) { "not a rename" }
    check(RenameRequest.requested("Rinomina matematica.py in utils.py.", listOf(FIRST)) == ("matematica.py" to "utils.py")) { "own pair wins" }
    check(RenameRequest.requested(REDO, listOf("Rinomina a.py in b.py.", FIRST)) == utilsToMatematica) { "most recent earlier pair" }
    check(RenameRequest.requested(REDO, listOf(FIRST, "Riassumi utils.py.")) == utilsToMatematica) { "later non-rename ignored" }
}

private fun directionIsChecked() {
    val fromWrong = ConversationFinalGate.review(redoRun().also { done(it, ProjectMoveTool.NAME, move("matematica.py", "utils.py")) },
        offeredTools, REDO, "Ecco.", "", { null })
    check(fromWrong.problem == ConversationFinalGate.Problem.ACTION_NOT_PERFORMED && fromWrong.forcedTools == setOf(ProjectMoveTool.NAME)) { "wrong direction is not done" }
    check("Not executed: rename or move utils.py to matematica.py" in fromWrong.notes.single()) { "note: ${fromWrong.notes}" }
    val right = redoRun().also { done(it, ProjectMoveTool.NAME, move("utils.py", "matematica.py")) }
    check(ConversationFinalGate.review(right, offeredTools, REDO, "Ecco.", "", { null }).problem == ConversationFinalGate.Problem.NONE) { "right direction" }
    check(ConversationFinalGate.review(right, offeredTools, REDO, "Ecco.", "", { setOf("utils.py") }).problem == ConversationFinalGate.Problem.ACTION_NOT_PERFORMED) { "final state still has the source" }
}

private fun redoRun() = ConversationRun(identity, GenerationRequest(history, "fixture", GenerationParameters(64, 0.0)), emptyList(), 8, 5000)

private fun wrongDirectionIsCorrected() {
    ConversationFixture().use { fixture ->
        val run = renameRun(fixture, history) { messages ->
            when {
                messages.count { it.role == "tool" } == 0 -> WRONG
                messages.last().role == "user" -> RIGHT
                else -> "Ho rifatto la rinomina."
            }
        }
        check(run.state == "COMPLETED" && fixture.turns.size == 4) { "state ${run.state} turns ${fixture.turns.size} ${run.error}" }
        check(run.progress.done.any { it.tool == ProjectMoveTool.NAME && it.paths == listOf("utils.py", "matematica.py") }) { "real move recorded" }
        check(run.transcript.any { it.role == "user" && it.content.startsWith("The change is not done (rename or move utils.py to matematica.py)") }) { "one correction" }
        check("Not executed" !in run.output) { run.output }
    }
}

private fun wrongDirectionTwiceIsNoted() {
    ConversationFixture().use { fixture ->
        val run = renameRun(fixture, history) { messages ->
            when {
                messages.count { it.role == "tool" } == 0 || messages.last().role == "user" -> WRONG
                else -> "Ho rifatto la rinomina."
            }
        }
        check(run.state == "COMPLETED") { "state ${run.state} ${run.error}" }
        check("Not executed: rename or move utils.py to matematica.py (no project.move_file succeeded for these paths)." in run.output) { run.output }
    }
}

/** An internal correction turn is not a user request: a redo after a correction still takes the earlier rename request. */
private fun correctionsAreNotRequests() {
    val notDone = ConversationFinalGate.correction(ConversationFinalGate.Finding(ConversationFinalGate.Problem.ACTION_NOT_PERFORMED,
        setOf(ProjectMoveTool.NAME), listOf("rename or move utils.py to matematica.py")))
    val notVerified = ConversationFinalGate.correction(ConversationFinalGate.Finding(ConversationFinalGate.Problem.RUN_NOT_VERIFIED,
        reasons = listOf("run tests")))
    check(ConversationFinalGate.isCorrection(notDone) && ConversationFinalGate.isCorrection(notVerified)) { "corrections recognised" }
    check(!ConversationFinalGate.isCorrection(REDO) && !ConversationFinalGate.isCorrection(FIRST)) { "user requests are not corrections" }
    val messages = listOf(ChatMessage("user", FIRST), ChatMessage("assistant", "Fatto."), ChatMessage("user", notDone),
        ChatMessage("assistant", "Ecco."), ChatMessage("user", notVerified), ChatMessage("assistant", "Ecco."), ChatMessage("user", REDO))
    val earlier = ConversationFinalGate.earlierRequests(messages)
    check(earlier == listOf(FIRST)) { "earlier requests without corrections: $earlier" }
    check(RenameRequest.requested(REDO, earlier) == utilsToMatematica) { "redo after corrections keeps the pair" }
    check(ConversationFinalGate.earlierRequests(listOf(ChatMessage("user", REDO))).isEmpty()) { "only the current request" }
}
