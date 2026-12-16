package nodellm.android

import nodellm.core.*
import nodellm.gateway.NativePrompt

/**
 * Regression (24 November, phone): "Ciao" called skills.read and then answered off-topic. A SHORT turn with tools on offer
 * bans the call opening at sampling time, whatever work tools are offered; the prompt bytes do not change, and STANDARD turns keep tool calls allowed.
 */
fun main() {
    val skills = ModelTool("skills.read", "Read a node skill.", "name", "Skill name.")
    val question = ModelTool("user.ask", "Ask the user.", "question", "Question.")
    val web = ModelTool("web.search", "Search the web.", "query", "Search query.")
    val alwaysOffered = GenerationParameters(thinkingEffort = "medium", tools = listOf(skills, question))
    val greeting = listOf(ChatMessage("user", "Ciao"))
    // Every opening the MiniCPM parser accepts is banned for a SHORT turn, joined by newlines.
    val miniCpm = ToolProtocols.callOpenings(ToolProtocols.MINICPM_XML).joinToString("\n")
    val generic = ToolProtocols.callOpenings(ToolProtocols.GENERIC).joinToString("\n")
    val standard = listOf(ChatMessage("user", "Dimostra che √2 è irrazionale"))

    check(NativePrompt("CUSTOM", alwaysOffered, turnMessages = greeting).toolCallOpening == miniCpm && miniCpm.contains("<function=")) { "SHORT turn bans every opening" }
    check(NativePrompt("CUSTOM", alwaysOffered, turnMessages = standard).toolCallOpening == null) { "STANDARD turn keeps tool calls" }
    check(NativePrompt("CUSTOM", GenerationParameters(thinkingEffort = "medium", tools = listOf(skills, question, web)), turnMessages = greeting).toolCallOpening == miniCpm) { "a work tool does not lift the greeting block" }
    check(NativePrompt("CUSTOM", GenerationParameters(thinkingEffort = "medium"), turnMessages = greeting).toolCallOpening == null) { "no tools offered, nothing to block" }
    check(NativePrompt("CUSTOM", alwaysOffered, protocol = null, turnMessages = greeting).toolCallOpening == null) { "no protocol, no call opening" }
    check(NativePrompt("CUSTOM", alwaysOffered, protocol = ToolProtocols.GENERIC, turnMessages = greeting).toolCallOpening == generic) { "generic protocol shares the opening" }
    check(TurnComplexity.blocksToolCalls(TurnWeight.SHORT, toolsOffered = true) && !TurnComplexity.blocksToolCalls(TurnWeight.STANDARD, toolsOffered = true)) { "flag by weight" }
    check(NativePrompt("CUSTOM", alwaysOffered, turnMessages = listOf(ChatMessage("user", "ok"))).toolCallOpening == miniCpm) { "ok with tools offered is blocked" }

    // A step whose run offered tools but closed them bans the openings too; a run without tools bans nothing.
    check(NativePrompt("CUSTOM", GenerationParameters(thinkingEffort = "medium", callsBlocked = true), turnMessages = standard).toolCallOpening == miniCpm) { "closed step bans openings" }

    // The block is sampling-only: the same turn renders identical prompt bytes whether or not the opening is banned.
    val encodedShort = NativePrompt("CUSTOM", alwaysOffered, turnMessages = greeting).encode(greeting).second.map { it.toList() }
    val encodedStandard = NativePrompt("CUSTOM", alwaysOffered, turnMessages = standard).encode(standard).second.map { it.toList() }
    check(encodedShort.first() == encodedStandard.first()) { "system bytes unchanged by the block" }
    println("Tool call block checks passed: SHORT turns with tools on offer ban the call opening; STANDARD and tool-less turns do not")
}
