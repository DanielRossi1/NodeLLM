package nodellm.android

import java.time.ZoneId
import java.time.ZonedDateTime
import nodellm.core.*
import nodellm.gateway.NativePrompt

/** The system prompt carries the visual pointer only when a turn needs it, and it is appended last so earlier prompt text stays byte-identical. */
fun main() {
    val now = ZonedDateTime.of(2026, 12, 14, 9, 0, 0, 0, ZoneId.of("Europe/Rome"))
    val chart = ModelTool("chart.create", "Draw a chart.", "data", "Chart JSON.")
    val pointer = VisualFormatting.POINTER
    fun system(messages: List<ChatMessage>, tools: List<ModelTool> = emptyList(), skills: String = ""): String =
        NativePrompt("", GenerationParameters(thinkingEffort = "low", tools = tools, skillContext = skills), now = now, turnMessages = messages)
            .encode(messages).second.first().toString(Charsets.UTF_8)
    val chat = listOf(ChatMessage("user", "Ciao, come stai?"))
    val defaultSystem = system(chat)
    check(!defaultSystem.contains(pointer) && !defaultSystem.contains("```chart")) { "a default chat has no pointer" }
    check(system(listOf(ChatMessage("user", "Fammi un grafico delle vendite"))).contains(pointer)) { "Italian request adds the pointer" }
    check(system(listOf(ChatMessage("user", "draw a chart of the sales"))).contains(pointer)) { "English request adds the pointer" }
    check(system(listOf(ChatMessage("user", "Crea un diagramma")), emptyList()).contains(pointer)) { "Italian diagram adds the pointer" }
    check(system(chat, listOf(chart)).contains(pointer)) { "chart.create offered adds the pointer" }
    check(!system(listOf(ChatMessage("user", "Ciao"), ChatMessage("assistant", "Ecco il grafico."), ChatMessage("user", "Grazie"))).contains(pointer)) {
        "assistant text never adds the pointer"
    }
    val later = listOf(ChatMessage("user", "Ciao, come stai?"), ChatMessage("assistant", "Bene."), ChatMessage("user", "Fammi un grafico"))
    val laterSystem = system(later)
    check(laterSystem.contains(pointer) && laterSystem.startsWith(defaultSystem)) { "a later mention appends the pointer after the unchanged prefix" }
    check(system(listOf(ChatMessage("user", "Ciao, come stai?"), ChatMessage("assistant", "Bene."), ChatMessage("user", "Grazie"))) == defaultSystem) {
        "a later turn without a mention keeps the default prefix"
    }
    // With a listed skills index the pointer still follows the unchanged prefix: it is the last part of the system text, after the skills span.
    val skills = "${NodeInstructions.SKILLS_INDEX_HEADER}\n- Design: how to lay out a page."
    val skilledDefault = system(chat, skills = skills)
    val skilledLater = system(later, skills = skills)
    check(skilledLater.contains(pointer) && skilledLater.startsWith(skilledDefault)) { "skills keep the pointer after the unchanged prefix" }
    check(skilledLater.indexOf("Design: how to lay out") < skilledLater.indexOf(pointer) && skilledLater.endsWith(pointer)) { "the pointer follows the skills span" }
    check(!skilledDefault.contains(pointer) && system(chat, skills = skills) == skilledDefault) { "skills alone add no pointer" }
    // A follow-up after a drawn chart: the system message stays byte-identical and the follow-up guidance sits in the latest user turn.
    val drawn = "Ecco:\n```chart\n{\"type\":\"line\"}\n```"
    val followUp = listOf(ChatMessage("user", "Fammi un grafico"), ChatMessage("assistant", drawn), ChatMessage("user", "e a aprile 200?"))
    check(system(followUp) == defaultSystem) { "a follow-up after a chart keeps the default system message" }
    fun tail(messages: List<ChatMessage>): String = NativePrompt("", GenerationParameters(thinkingEffort = "low", tools = emptyList(), skillContext = ""),
        now = now, turnMessages = messages).encode(messages).second.last().toString(Charsets.UTF_8)
    check(tail(followUp).contains(VisualFormatting.FOLLOW_UP)) { "the latest user turn carries the follow-up guidance" }
    check(!tail(listOf(ChatMessage("user", "Ciao"), ChatMessage("assistant", "Bene."), ChatMessage("user", "e a aprile 200?"))).contains(VisualFormatting.FOLLOW_UP)) {
        "a follow-up without a drawn reply gets no guidance"
    }
    check(tail(followUp).contains(VisualFormatting.FOLLOW_UP) && VisualFormatting.holdsDrawing(drawn) && !VisualFormatting.holdsDrawing("Il grafico è pronto.")) {
        "only a reply with a chart or diagram fence counts as a drawing"
    }
    println("Visual pointer prompt checks passed: the pointer appears for chart requests and chart tools, never for assistant text, and is appended after the default prefix and the skills span")
}
