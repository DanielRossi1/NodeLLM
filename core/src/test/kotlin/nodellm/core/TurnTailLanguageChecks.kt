package nodellm.core

import java.time.ZonedDateTime

/** Regression (24 November, phone): an English tail after the user's text pulled "Ciao" into an English reply. Every tail piece must end with the language instruction. */
fun main() {
    val now = ZonedDateTime.parse("2026-11-24T09:05:00+01:00[Europe/Rome]")
    val efforts = listOf("low", "medium", "high", "auto")
    val drawing = VisualFormatting.hint("Disegna un grafico delle vendite")
    check(drawing.isNotBlank()) { "drawing request yields a hint" }
    val pieces = efforts.map { DeliberationGuidance.depth(it) } + listOf(TurnTail.CODE_REMINDER, drawing, NowContext.turnNote(now))
    for (piece in pieces) check(piece.endsWith(TurnTail.LANGUAGE)) { "tail piece lacks the language instruction: ${piece.take(60)}" }
    for (effort in efforts) for (code in listOf(false, true)) for (hint in listOf("", drawing)) {
        val tail = TurnTail.render(now, effort, hint, code)
        for (block in tail.split("\n\n")) check(block.endsWith(TurnTail.LANGUAGE)) { "block without language instruction: ${block.take(60)}" }
        check(tail.endsWith(TurnTail.LANGUAGE)) { "rendered tail ends with the language instruction" }
    }
    check(TurnTail.shortTail(now, "Che ore sono?")?.endsWith(TurnTail.LANGUAGE) == true) { "the time note of a short time question ends with the language instruction" }
    check(TurnTail.LANGUAGE.length <= 60 && "same language" in TurnTail.LANGUAGE) { "short, explicit instruction" }
    println("Turn tail language checks passed: every tail piece ends with the same-language instruction, including drawing, code and time notes")
}
