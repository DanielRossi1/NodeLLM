package nodellm.gateway

import nodellm.core.*

/** an answer sentence that a gate note refutes is marked in place; a sentence no note refutes is left as the model wrote it. */
fun main() {
    deniedDeleteIsMarked()
    failedTestsAreMarked()
    plainAnswerUnchanged()
    println("Conversation note checks passed: refuted delete and test sentences are marked, unrelated sentences are not")
}

private fun deniedDeleteIsMarked() {
    val sentence = "The file `tests/test_media.py` was already deleted in the previous step."
    val finding = review(newRun(), "Elimina tests/test_media.py.", "$sentence If you need it removed again, tell me.")
    check(finding.problem == ConversationFinalGate.Problem.ACTION_NOT_PERFORMED) { "delete not performed: ${finding.problem}" }
    check(finding.contradicted == setOf(sentence)) { "only the false sentence is marked: ${finding.contradicted}" }
    val marked = ConversationFinalGate.mark("$sentence If you need it removed again, tell me.", finding)
    check(marked.startsWith("$sentence [Contradicted by the note below] If you need")) { "marked in place: $marked" }
}

private fun failedTestsAreMarked() {
    val run = newRun()
    ConversationProgress.record(run, ToolCall("c", CodeRunTool.NAME, mapOf("code" to "x")), failed = true, output = "failed")
    val answer = "Fatto. The tests are now running successfully."
    val finding = review(run, "Esegui tutti i test.", answer)
    check(finding.notes.any { it.startsWith("Not verified: tests were not run successfully") }) { "test note: ${finding.notes}" }
    check(finding.contradicted == setOf("The tests are now running successfully.")) { "test sentence marked: ${finding.contradicted}" }
    check(ConversationFinalGate.mark(answer, finding) == "Fatto. The tests are now running successfully. [Contradicted by the note below]") { "mark output" }
    check(ClaimLexicon.claims("The server is running successfully.").none { it.kind == WorkKind.TESTS }) { "a server is not a test run" }
}

private fun plainAnswerUnchanged() {
    val answer = "Ciao, come posso aiutarti?"
    val finding = review(newRun(), "Ciao", answer)
    check(finding.problem == ConversationFinalGate.Problem.NONE && finding.contradicted.isEmpty()) { "no note, no mark" }
    check(ConversationFinalGate.mark(answer, finding) == answer) { "answer untouched" }
}
