package nodellm.gateway

import nodellm.core.*

/** the requested rename (source and target) is stated in the step context, redo requests included, until it is done. */
fun main() {
    ConversationFixture().use { fixture ->
        val messages = listOf(ChatMessage("user", "Rinomina `utils.py` in `matematica.py`"), ChatMessage("assistant", "Fatto."), ChatMessage("user", "Rifai la rinomina."))
        val id = fixture.conversations.submit(fixture.first, GenerationRequest(messages, "fixture", GenerationParameters(512, 0.0, approvalMode = "auto_allowed")),
            listOf("code.run"))["id"] as String
        fixture.terminal(id)
        val line = "Requested rename: utils.py → matematica.py (source → target)."
        check(fixture.turns.isNotEmpty() && fixture.turns[0].second.turnNotes.contains(line)) { "the redo must state the pair: ${fixture.turns.firstOrNull()?.second?.turnNotes}" }
    }
    val run = ConversationRun(Identity("rename-note", "native", Role.MASTER, Scopes.user),
        GenerationRequest(listOf(ChatMessage("user", "Rinomina utils.py in matematica.py")), "fixture", GenerationParameters(512, 0.0)), emptyList(), 4, 5000)
    check(ConversationStepNote.renameLine(run) == "Requested rename: utils.py → matematica.py (source → target).") { "${ConversationStepNote.renameLine(run)}" }
    val plain = ConversationRun(Identity("rename-note", "native", Role.MASTER, Scopes.user),
        GenerationRequest(listOf(ChatMessage("user", "Spiega le funzioni")), "fixture", GenerationParameters(512, 0.0)), emptyList(), 4, 5000)
    check(ConversationStepNote.renameLine(plain) == null) { "no rename, no note" }
    val full = ConversationRun(Identity("rename-note", "native", Role.MASTER, Scopes.user),
        GenerationRequest(listOf(ChatMessage("user", "Rinomina utils.py in matematica.py")), "fixture",
            GenerationParameters(512, 0.0, skillContext = "s".repeat(16_000))), emptyList(), 4, 5000)
    val prepared = ConversationParameters.prepare(full, 512)
    check(prepared.skillContext == "s".repeat(16_000) && prepared.turnNotes.contains("Requested rename: utils.py → matematica.py")) { "notes ${prepared.turnNotes.length}" }
    println("ConversationRenameNoteChecks passed")
}
