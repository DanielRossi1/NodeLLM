package nodellm.gateway

import nodellm.core.*

fun main() {
    finalStateRules()
    println("Conversation final-state checks passed: restore, create, delete and rename against the final project files")
}

/** Final project state: a performed file claim holds only if the project at the end of the run agrees with it. */
private fun finalStateRules() {
    val erased = newRun()
    done(erased, ProjectWriteTool.NAME, mapOf("path" to "utils.py", "content" to "x"))
    done(erased, ProjectDeleteTool.NAME, mapOf("path" to "utils.py"))
    val restored = ConversationFinalGate.review(erased, offeredTools, "Ciao", "Ho ripristinato utils.py.", "") { setOf("tests/test_somma.py") }
    check(restored.problem == ConversationFinalGate.Problem.ACTION_NOT_PERFORMED && restored.forcedTools == setOf(ProjectEditTool.NAME, ProjectWriteTool.NAME)) { "restore after delete" }
    check(restored.notes == listOf("Not verified: utils.py is not in the final project.")) { restored.notes.toString() }
    check(review(erased, "Ciao", "Ho ripristinato utils.py.").problem == ConversationFinalGate.Problem.NONE) { "unknown files leave the tool rule only" }
    val kept = ConversationFinalGate.review(erased, offeredTools, "Ciao", "Ho ripristinato utils.py.", "") { setOf("utils.py") }
    check(kept.problem == ConversationFinalGate.Problem.NONE) { "restore kept in final project" }
    check(ConversationFinalGate.review(erased, offeredTools, "Ciao", "Ho ripristinato utils.py.", "") { setOf("tests/utils.py") }.problem == ConversationFinalGate.Problem.NONE) { "restore by suffix path" }
    check(ConversationFinalGate.review(erased, offeredTools, "Ciao", "Non ho ripristinato utils.py.", "") { setOf("x.py") }.problem == ConversationFinalGate.Problem.NONE) { "negated restore" }
    check(ConversationFinalGate.review(erased, offeredTools, "Ciao", "Ripristinerò utils.py domani.", "") { setOf("x.py") }.problem == ConversationFinalGate.Problem.NONE) { "future restore" }
    val created = newRun()
    done(created, ProjectWriteTool.NAME, mapOf("path" to "docs/notes.md", "content" to "x"))
    done(created, ProjectDeleteTool.NAME, mapOf("path" to "docs/notes.md"))
    check(ConversationFinalGate.review(created, offeredTools, "Ciao", "Ho creato docs/notes.md.", "") { setOf("x.py") }.problem == ConversationFinalGate.Problem.ACTION_NOT_PERFORMED) { "created then deleted" }
    val deleted = newRun()
    done(deleted, ProjectDeleteTool.NAME, mapOf("path" to "old.py"))
    check(ConversationFinalGate.review(deleted, offeredTools, "Ciao", "Ho eliminato old.py.", "") { setOf("new.py") }.problem == ConversationFinalGate.Problem.NONE) { "deleted and absent" }
    check(ConversationFinalGate.review(deleted, offeredTools, "Ciao", "Ho eliminato old.py.", "") { setOf("old.py") }.problem == ConversationFinalGate.Problem.ACTION_NOT_PERFORMED) { "deleted but still present" }
    val renamed = newRun()
    done(renamed, ProjectMoveTool.NAME, move("utils.py", "matematica.py"))
    check(ConversationFinalGate.review(renamed, offeredTools, "Ciao", "Ho rinominato utils.py in matematica.py.", "") { setOf("matematica.py") }.problem == ConversationFinalGate.Problem.NONE) { "rename final state" }
    check(ConversationFinalGate.review(renamed, offeredTools, "Ciao", "Ho rinominato utils.py in matematica.py.", "") { setOf("utils.py", "matematica.py") }.problem == ConversationFinalGate.Problem.ACTION_NOT_PERFORMED) { "rename source still present" }
    check(review(newRun(), "Ciao", "Il file è stato ripristinato.").problem == ConversationFinalGate.Problem.ACTION_NOT_PERFORMED) { "restore without tool" }
    var reads = 0
    ConversationFinalGate.review(erased, offeredTools, "Ciao", "Ho ripristinato utils.py.", "") { reads++; setOf("utils.py") }
    check(reads == 1) { "project read once for a named path" }
    ConversationFinalGate.review(newRun(), offeredTools, "Ciao", "Il file contiene due funzioni.", "") { reads++; null }
    check(reads == 1) { "no project read without file claims" }
}
