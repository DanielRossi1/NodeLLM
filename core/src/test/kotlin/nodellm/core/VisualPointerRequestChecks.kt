package nodellm.core

/** The visual pointer is in the system prompt only for a chart or diagram tool offer or a user turn that names one. */
fun main() {
    val none = emptySet<String>()
    fun user(text: String) = ChatMessage("user", text)
    val pointer = VisualFormatting.POINTER
    check(!VisualPointerRequest.needed(listOf(user("Ciao, come stai?")), none)) { "a default chat has no pointer" }
    check(!VisualPointerRequest.needed(emptyList(), none)) { "no messages, no pointer" }
    check(VisualPointerRequest.needed(listOf(user("fammi un grafico")), none)) { "Italian grafico" }
    check(VisualPointerRequest.needed(listOf(user("draw a chart of the sales")), none)) { "English chart" }
    check(VisualPointerRequest.needed(listOf(user("Disegna un diagramma del processo")), none)) { "Italian diagramma" }
    for (word in listOf("grafici", "istogramma", "schemi", "schema", "flowchart", "plot", "graphs")) {
        check(VisualPointerRequest.needed(listOf(user("Mostra il $word")), none)) { "word $word" }
    }
    check(VisualPointerRequest.needed(listOf(user("fammi gli schemi")), none)) { "Italian schemi" }
    check(!VisualPointerRequest.needed(listOf(user("ricetta della torta di mele")), none)) { "torta is a cake, not a chart" }
    check(!VisualPointerRequest.needed(listOf(user("Il flusso del fiume è lento")), none)) { "flusso is a flow of water, not a diagram" }
    check(VisualPointerRequest.needed(listOf(user("FAMMI UN GRAFICO")), none)) { "case-insensitive" }
    check(VisualPointerRequest.needed(listOf(user("Leggi il grafico-dati.md")), none)) { "punctuation separates words" }
    check(!VisualPointerRequest.needed(listOf(user("Parlami di cartografia")), none)) { "whole words only" }
    check(!VisualPointerRequest.needed(listOf(ChatMessage("assistant", "Ecco il grafico e lo schema.")), none)) { "assistant text never counts" }
    check(!VisualPointerRequest.needed(listOf(user("ciao"), ChatMessage("assistant", "Il diagramma è pronto."), user("grazie")), none)) { "assistant text in a later pair" }
    check(!VisualPointerRequest.needed(listOf(user("fammi un grafico"), ChatMessage("assistant", "Ok."), user("grazie")), none)) { "an earlier user turn does not add the pointer to a later turn" }
    check(VisualPointerRequest.needed(listOf(user("ciao"), ChatMessage("assistant", "Ok."), user("fammi un grafico")), none)) { "the latest user turn adds the pointer" }
    check(VisualPointerRequest.needed(emptyList(), setOf("chart.create"))) { "chart.create offered" }
    check(VisualPointerRequest.needed(emptyList(), setOf("diagram.create"))) { "diagram.create offered" }
    check(!VisualPointerRequest.needed(emptyList(), setOf("web.search", "user.ask"))) { "other tools do not add the pointer" }
    check(!ResponseFormatting.CONTEXT.contains(pointer)) { "base formatting context has no pointer; the prompt appends it" }
    println("Visual pointer request checks passed: default chats omit the pointer, user turns and offered chart tools add it, assistant text never does")
}
