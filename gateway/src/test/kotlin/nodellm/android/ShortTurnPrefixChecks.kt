package nodellm.android

import java.time.ZoneId
import java.time.ZonedDateTime
import nodellm.core.*
import nodellm.gateway.NativePrompt

/**
 * Prefix sharing of the turns that reuse the plain chat snapshot. The native cache saves a snapshot per exact system-message
 * length and restores only that length, so every turn of a chat must render the plain system message byte for byte unless it
 * offers a different tool set. Regression (16 December, phone): "grazie" after a chart request was a SHORT turn with the plain
 * tools, but the visual pointer stayed in the system message for the whole chat: 1270 system tokens instead of 1175, reused=0,
 * and 1441 prompt tokens prefilled (about 165 s).
 */
fun main() {
    val now = ZonedDateTime.of(2026, 12, 16, 9, 0, 0, 0, ZoneId.of("Europe/Rome"))
    val tools = listOf(ModelTool("skills.read", "Read a node skill.", "name", "Skill name."), ModelTool("user.ask", "Ask the user.", "question", "Question."))
    val parameters = GenerationParameters(thinkingEffort = "low", tools = tools, cacheOwner = "owner-1")
    val pointer = VisualFormatting.POINTER
    fun prompt(turns: List<ChatMessage>, params: GenerationParameters = parameters): Pair<Array<ByteArray>, Array<ByteArray>> =
        NativePrompt("", params, now = now, turnMessages = turns).encode(turns)
    fun system(turns: List<ChatMessage>, params: GenerationParameters = parameters): String = prompt(turns, params).second.first().toString(Charsets.UTF_8)

    val plain = system(listOf(ChatMessage("user", "Ciao")))
    val chartRequest = listOf(ChatMessage("user", "Fammi un grafico delle vendite"))
    val afterChart = chartRequest + listOf(ChatMessage("assistant", "Ecco il grafico."), ChatMessage("user", "grazie"))
    check(system(afterChart) == plain) { "a SHORT turn after a chart request keeps the plain system message byte for byte" }
    check(system(listOf(ChatMessage("user", "Ciao"), ChatMessage("assistant", "Ciao!"), ChatMessage("user", "Come va?"))) == plain) {
        "an ordinary later turn keeps the plain system message"
    }
    check(system(chartRequest).removePrefix(plain) == "\n\n$pointer") { "the chart request appends only the pointer after the plain system message" }

    val short = prompt(listOf(ChatMessage("user", "Ciao")))
    val standard = prompt(listOf(ChatMessage("user", "Spiega la differenza fra un compilatore e un interprete in dettaglio")))
    check(short.second.first().contentEquals(standard.second.first())) { "SHORT and STANDARD turns share the system message bytes" }
    check(short.first.first().contentEquals("system".toByteArray()) && standard.first.first().contentEquals("system".toByteArray())) {
        "both turns render the system message first"
    }
    val shortTools = NativePrompt("", parameters, now = now, turnMessages = listOf(ChatMessage("user", "Ciao"))).tools
    val standardTools = NativePrompt("", parameters, now = now, turnMessages = listOf(ChatMessage("user", "Spiega la differenza"))).tools
    check(shortTools.contentEquals(standardTools)) { "SHORT and STANDARD turns offer the same tool block" }
    println("Short turn prefix checks passed: a SHORT turn after a chart request renders the plain system message, and SHORT and STANDARD turns share the system and tool blocks")
}
