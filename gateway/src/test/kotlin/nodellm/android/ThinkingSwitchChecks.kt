package nodellm.android

import nodellm.core.*
import nodellm.gateway.NativePrompt

/** SHORT turns switch the reasoning block off (except effort high); the stable system bytes never change with the switch. */
fun main() {
    val greeting = listOf(ChatMessage("user", "Ciao"))
    val standard = listOf(ChatMessage("user", "Dimostra che √2 è irrazionale"))
    check(!NativePrompt("CUSTOM", GenerationParameters(thinkingEffort = "medium"), turnMessages = greeting).thinking) { "medium SHORT is off" }
    check(!NativePrompt("CUSTOM", GenerationParameters(thinkingEffort = "auto"), turnMessages = greeting).thinking) { "auto SHORT is off" }
    check(NativePrompt("CUSTOM", GenerationParameters(thinkingEffort = "high"), turnMessages = greeting).thinking) { "explicit high keeps thinking for SHORT" }
    check(NativePrompt("CUSTOM", GenerationParameters(thinkingEffort = "medium"), turnMessages = standard).thinking) { "STANDARD keeps thinking" }
    check(NativePrompt("CUSTOM", GenerationParameters(thinkingEffort = "auto", latestUserReply = "Ciao"), turnMessages = standard).thinking == false) { "client reply is the latest turn" }
    check(NativePrompt("CUSTOM", GenerationParameters(thinkingEffort = "low"), turnMessages = standard).thinking == false) { "low stays off" }
    check(NativePrompt("CUSTOM", GenerationParameters(thinkingEffort = "medium")).thinking) { "no turn text keeps the effort rule" }
    val code = ModelTool("code.run", "Execute synchronous JavaScript.", "code", "JavaScript source code.")
    check(!NativePrompt("CUSTOM", GenerationParameters(thinkingEffort = "medium", tools = listOf(code)), turnMessages = greeting).thinking) { "a greeting with work tools offered is still SHORT: no thinking at medium" }

    // The switch changes only the latest turn: system bytes and every earlier turn are identical for SHORT and STANDARD.
    for (effort in listOf("medium", "high")) {
        val parameters = GenerationParameters(thinkingEffort = effort, personalInstructions = "PERSONAL", clientInstructions = "CLIENT")
        val history = listOf(ChatMessage("user", "Prima domanda"), ChatMessage("assistant", "Prima risposta"))
        val shortEncoded = NativePrompt("CUSTOM", parameters, turnMessages = history + ChatMessage("user", "Ciao")).encode(history + ChatMessage("user", "Ciao"))
        val longText = "Spiega la differenza fra un compilatore e un interprete in dettaglio"
        val standardEncoded = NativePrompt("CUSTOM", parameters, turnMessages = history + ChatMessage("user", longText)).encode(history + ChatMessage("user", longText))
        check(shortEncoded.second.first().toList() == standardEncoded.second.first().toList()) { "system bytes identical ($effort)" }
        check(shortEncoded.second[1].toList() == standardEncoded.second[1].toList()) { "earlier turns identical ($effort)" }
        check(shortEncoded.first.map { it.toList() } == standardEncoded.first.map { it.toList() }) { "roles identical ($effort)" }
    }
    // Regression (24 November, phone): every chat offers skills.read and user.ask, which made "Ciao" STANDARD and reasoned.
    // The class now follows the text alone (25 November), so no offered tool changes it.
    val alwaysOffered = listOf(ModelTool("skills.read", "Read a node skill.", "name", "Skill name."), ModelTool("user.ask", "Ask the user.", "question", "Question."))
    check(!NativePrompt("CUSTOM", GenerationParameters(thinkingEffort = "medium", tools = alwaysOffered), turnMessages = greeting).thinking) { "always-offered tools keep a greeting SHORT" }
    check(!NativePrompt("CUSTOM", GenerationParameters(thinkingEffort = "medium", tools = alwaysOffered + code), turnMessages = greeting).thinking) { "a work tool does not change a greeting: SHORT, no thinking" }
    val saver = ModelTool("skills.create", "Save a skill.", "name", "Skill name.")
    check(!NativePrompt("CUSTOM", GenerationParameters(thinkingEffort = "medium", tools = alwaysOffered + saver), turnMessages = greeting).thinking) { "the default skill saver keeps a greeting SHORT" }
    // The per-generation diagnostic names the switch and the offered tools, never the user's text.
    check(NativePrompt("CUSTOM", GenerationParameters(thinkingEffort = "auto", tools = alwaysOffered + saver), turnMessages = listOf(ChatMessage("user", "Ciao"))).diagnostic ==
        "turn=SHORT thinking=false effort=auto tools=skills.read,user.ask,skills.create") { "diagnostic line" }
    println("Thinking switch checks passed: SHORT turns disable reasoning except at effort high, and the system prefix bytes are unchanged")
}
