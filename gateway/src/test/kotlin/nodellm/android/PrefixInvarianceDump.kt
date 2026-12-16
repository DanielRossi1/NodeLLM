package nodellm.android

import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Base64
import nodellm.core.*
import nodellm.gateway.NativePrompt

/**
 * Prints the real NativePrompt encodings of a warm-up and of a SHORT and a STANDARD turn that share one signature, one
 * line per scenario: name, thinking, then base64 roles, base64 contents and base64 tool JSON. Read by tools/prefix_invariance_checks.py.
 */
fun main() {
    val now = ZonedDateTime.of(2026, 11, 24, 9, 0, 0, 0, ZoneId.of("Europe/Rome"))
    val tools = listOf(ModelTool("skills.read", "Read a node skill.", "name", "Skill name."), ModelTool("user.ask", "Ask the user.", "question", "Question."))
    val base = GenerationParameters(maximumTokens = 512, thinkingEffort = "medium", personalInstructions = "Be brief.",
        skillContext = "Skill A: greet", tools = tools, cacheOwner = "owner-1")
    val warmTurn = listOf(ChatMessage("user", "Warm-up."))
    val shortTurn = listOf(ChatMessage("user", "Ciao"))
    val standardTurn = listOf(ChatMessage("user", "Spiega la differenza fra un compilatore e un interprete in dettaglio"))
    val warm = PrefixSignature.decode(PrefixSignature.of(base, promptTokens = 1331, rate = PrefixRate(1024, 26_000)).encode()).warmUpParameters()
    val scenarios = listOf(
        Triple("warm", NativePrompt("SYSTEM", warm, now = now, turnMessages = warmTurn), warmTurn),
        Triple("short", NativePrompt("SYSTEM", base, now = now, turnMessages = shortTurn), shortTurn),
        Triple("standard", NativePrompt("SYSTEM", base, now = now, turnMessages = standardTurn), standardTurn))
    val encode = { text: String -> Base64.getEncoder().encodeToString(text.toByteArray()) }
    for ((name, prompt, turn) in scenarios) {
        val (roles, contents) = prompt.encode(turn)
        println(listOf(name, prompt.thinking.toString(),
            roles.joinToString(" ") { encode(String(it)) }, contents.joinToString(" ") { encode(String(it)) },
            encode(String(prompt.tools))).joinToString("\t"))
    }
}
