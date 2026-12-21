package nodellm.android

import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime
import nodellm.core.*
import nodellm.gateway.NativePrompt
import nodellm.gateway.ToolCallInstructions

/**
 * Not a check (it is not in tools/kotlin-checks.txt): writes the prompts a six-turn chat sends, exactly as NativePrompt encodes them, for the
 * host bench native/chat-turn-reuse-bench.cpp (docs/automatic-limits.md, "Reuse between chat turns"). `TurnTailDumpKt <output file> [turns]`.
 * Format, one block per turn: `TURN <thinking 0/1> <settled index or -1>`, `TOOLS <bytes>` and the tools JSON, `MSG <role> <bytes>` and the
 * content for every message, `SETTLED <bytes>` and the settled content. Every payload is followed by one newline.
 */
fun main(args: Array<String>) {
    val output = File(args[0])
    val turns = args.getOrNull(1)?.toIntOrNull() ?: 6
    val protocol = ToolProtocols.HERMES_JSON
    var tick = ZonedDateTime.of(2026, 12, 21, 9, 0, 0, 0, ZoneId.of("Europe/Rome"))
    val tools = listOf(ModelTool("skills.read", "Read a node skill.", "name", "Skill name."), ModelTool("user.ask", "Ask the user.", "question", "Question."))
    val base = ToolCallInstructions.apply(GenerationParameters(thinkingEffort = "low", tools = tools, cacheOwner = "owner-1"), protocol)
    val questions = listOf("Spiega la differenza fra un compilatore e un interprete in dettaglio", "E quali vantaggi ha la compilazione anticipata rispetto alla JIT?",
        "Fammi un esempio concreto con un piccolo programma in C e uno in Python", "Come misuro la differenza di prestazioni fra i due programmi?",
        "Quali errori comuni devo evitare quando faccio un benchmark di questo tipo?", "Riassumi tutto in cinque punti")
    val answer = "Una risposta di lunghezza tipica per un assistente: spiega il concetto, porta un esempio e chiude con un consiglio pratico. ".repeat(6)
    val history = mutableListOf<ChatMessage>()
    val out = StringBuilder()
    fun payload(label: String, text: ByteArray) { out.append("$label ${text.size}\n").append(text.toString(Charsets.UTF_8)).append('\n') }
    for (turn in 0 until turns) {
        history += ChatMessage("user", questions[turn % questions.size])
        tick = tick.plusMinutes(2) // the clock note changes every turn
        val prompt = NativePrompt("", base, protocol = protocol, now = tick, turnMessages = history)
        val (roles, contents) = prompt.encode(history)
        val settled = prompt.settledTurn(history)
        out.append("TURN ${if (prompt.thinking) 1 else 0} ${settled?.index ?: -1}\n")
        payload("TOOLS", prompt.tools)
        for (index in roles.indices) payload("MSG ${roles[index].toString(Charsets.UTF_8)}", contents[index])
        payload("SETTLED", settled?.content ?: ByteArray(0))
        history += ChatMessage("assistant", "$answer(turno $turn)")
    }
    output.writeText(out.toString())
    println("Wrote ${output.path}: $turns turns")
}
