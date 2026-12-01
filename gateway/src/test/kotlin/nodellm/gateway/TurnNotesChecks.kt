package nodellm.android

import nodellm.core.*
import nodellm.gateway.*

/**
 * The system message is byte-stable across turns of a chat: step notes and the Work file list reach only the latest user turn.
 * Regression: a file written by the previous turn changed the system message, so the saved prefix never matched (phone, 30 November).
 */
fun main() {
    val messages = listOf(ChatMessage("user", "First"), ChatMessage("assistant", "Answer"), ChatMessage("user", "Grazie"))
    val base = GenerationParameters(skillContext = "SKILL A", personalInstructions = "PERSONAL")
    fun render(parameters: GenerationParameters): Pair<String, String> {
        val contents = NativePrompt("SAVED", parameters).encode(messages).second
        return contents.first().toString(Charsets.UTF_8) to contents.last().toString(Charsets.UTF_8)
    }
    val (plainSystem, plainTurn) = render(base)
    val (notedSystem, notedTurn) = render(base.copy(turnNotes = "No more tool calls are available. Answer now."))
    check(notedSystem == plainSystem) { "a step note changed the system message" }
    check("No more tool calls are available" in notedTurn && "No more tool calls" !in plainTurn) { "the note belongs to the latest user turn" }
    check(plainTurn == "Grazie" && notedTurn.startsWith("Grazie\n\n")) { "user text stays first, notes follow it: $notedTurn" }

    val before = ProjectWriteTool.withContext(base, listOf(ProjectFileEntry("a.py", 10)), true, "")
    val after = ProjectWriteTool.withContext(base, listOf(ProjectFileEntry("a.py", 10), ProjectFileEntry("utils.py", 20)), true, "Project note")
    val (beforeSystem, beforeTurn) = render(before)
    val (afterSystem, afterTurn) = render(after)
    check(afterSystem == beforeSystem) { "the file list or project notes changed the system message" }
    check(beforeSystem == render(ProjectWriteTool.withContext(base, emptyList(), true, "")).first) { "an empty project keeps the same system message" }
    check("utils.py" in afterTurn && "utils.py" !in beforeTurn && "Project note" in afterTurn) { "files and notes belong to the latest user turn" }
    check("Project files (" in before.turnNotes && "Project files (" !in before.skillContext) { "the file list is not a system fact" }
    check(ProjectWriteTool.CONTEXT in before.skillContext) { "the fixed Work rule stays in the system message" }
    println("Turn notes checks passed: the system message is identical with and without step notes and Work file lists")
}
