package nodellm.android

import java.time.ZoneId
import java.time.ZonedDateTime
import nodellm.core.*
import nodellm.gateway.NativePrompt

/**
 * Regression (24 November, phone): "Ciao" was followed by English tail text (direct-reply hint, time note), and MiniCPM5
 * answered in English. A SHORT turn now reaches the model exactly as written; a time question still gets the node clock.
 */
fun main() {
    val now = ZonedDateTime.of(2026, 11, 24, 9, 5, 0, 0, ZoneId.of("Europe/Rome"))
    val skills = ModelTool("skills.read", "Read a node skill.", "name", "Skill name.")
    val question = ModelTool("user.ask", "Ask the user.", "question", "Question.")
    val code = ModelTool("code.run", "Execute synchronous JavaScript.", "code", "JavaScript source code.")
    val chat = GenerationParameters(thinkingEffort = "medium", tools = listOf(skills, question))
    fun latestTurn(text: String, parameters: GenerationParameters = chat): String {
        val turn = listOf(ChatMessage("user", text))
        return NativePrompt("SYSTEM", parameters, now = now, turnMessages = turn).encode(turn).second.last().toString(Charsets.UTF_8)
    }
    val clock = "The node's local time is 09:05 (Europe/Rome, UTC+01:00; UTC 08:05). ${TurnTail.LANGUAGE}"

    check(latestTurn("Ciao") == "Ciao") { "a greeting reaches the model unchanged" }
    check(latestTurn("grazie!") == "grazie!") { "small talk reaches the model unchanged" }
    check(latestTurn("Che ore sono?").endsWith(clock)) { "a time question keeps the node clock" }
    check(latestTurn("Che giorno è oggi?").endsWith(clock)) { "a date question keeps the node clock" }
    val standard = "Spiega la differenza fra un compilatore e un interprete in dettaglio"
    check(latestTurn(standard) == standard + "\n\n" + DeliberationGuidance.depth("medium") + "\n\n" +
        TurnHints.of(standard, setOf("skills.read", "user.ask")).joinToString("\n\n") + "\n\n" + NowContext.turnNote(now)) { "a STANDARD turn keeps its tail unchanged, with the web-off hint" }
    check(latestTurn("Ciao", chat.copy(tools = listOf(code))) == "Ciao") { "a greeting is SHORT by its text, also with a code executor offered: no work tail" }
    val drawing = "Disegna un grafico delle vendite"
    check(latestTurn(drawing).contains(VisualFormatting.hint(drawing)) && VisualFormatting.hint(drawing).isNotBlank()) { "a drawing request keeps its hint" }
    println("Short turn tail checks passed: greetings reach the model unchanged, time questions keep the node clock, standard and drawing turns keep their tails")
}
