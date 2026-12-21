package nodellm.android

import java.time.ZoneId
import java.time.ZonedDateTime
import nodellm.core.*
import nodellm.gateway.NativePrompt

/**
 * What the next turn of a chat shares with the previous prompt. The latest user message carries a per-turn tail (effort guidance,
 * clock, notes); once the turn is over the message is history and renders without it. So prompt N+1 repeats prompt N up to the tail
 * of N, and the native side keeps a checkpoint exactly there (native/step-checkpoint.hpp). These checks pin the Kotlin contract:
 * the settled turn that crosses the JNI boundary is byte for byte the message as the next prompt renders it, at the index the
 * native side expects, and everything before it is unchanged from turn to turn (a strict prefix of the rendered messages).
 */
fun main() {
    val now = ZonedDateTime.of(2026, 12, 21, 9, 0, 0, 0, ZoneId.of("Europe/Rome"))
    val tools = listOf(ModelTool("skills.read", "Read a node skill.", "name", "Skill name."), ModelTool("user.ask", "Ask the user.", "question", "Question."))
    val parameters = GenerationParameters(thinkingEffort = "low", tools = tools, cacheOwner = "owner-1")
    val questions = listOf("Spiega la differenza fra un compilatore e un interprete in dettaglio", "E quali vantaggi ha la compilazione anticipata rispetto alla JIT?",
        "Fammi un esempio concreto con un piccolo programma in C e uno in Python", "Come misuro la differenza di prestazioni fra i due programmi?",
        "Quali errori comuni devo evitare quando faccio un benchmark di questo tipo?", "Riassumi tutto in cinque punti")

    fun encode(turns: List<ChatMessage>, params: GenerationParameters = parameters, fixed: Boolean = false): Triple<List<String>, List<String>, nodellm.gateway.SettledTurn?> {
        val prompt = NativePrompt("", params, fixed, now = now, turnMessages = turns)
        val (roles, contents) = prompt.encode(turns)
        return Triple(roles.map { it.toString(Charsets.UTF_8) }, contents.map { it.toString(Charsets.UTF_8) }, prompt.settledTurn(turns))
    }

    // Six turns of one chat; the answers are what the model returned (reasoning is not part of the history).
    val history = mutableListOf<ChatMessage>()
    var previous: Triple<List<String>, List<String>, nodellm.gateway.SettledTurn?>? = null
    for ((turn, question) in questions.withIndex()) {
        history += ChatMessage("user", question)
        val now = encode(history)
        val settled = now.third
        check(settled != null) { "turn $turn: a STANDARD turn carries a tail, so it has a settled form" }
        check(now.second[settled.index] != settled.content.toString(Charsets.UTF_8)) { "turn $turn: the settled form differs from the prompt form (the tail is gone)" }
        check(now.first[settled.index] == "user" && settled.index == now.second.lastIndex) { "turn $turn: the settled index is the latest user message" }
        check(settled.content.toString(Charsets.UTF_8) == question) { "turn $turn: the settled form is the user's text as written" }
        check(now.second[settled.index].startsWith(question) && now.second[settled.index].length > question.length) { "turn $turn: the tail follows the text" }

        val before = previous
        if (before != null) {
            val settledBefore = before.third!!
            // Prompt N+1 repeats prompt N for every message before the latest user turn, and the latest user turn of N as its settled form.
            check(now.first.take(settledBefore.index) == before.first.take(settledBefore.index)) { "turn $turn: roles before the previous request are unchanged" }
            check(now.second.take(settledBefore.index) == before.second.take(settledBefore.index)) { "turn $turn: messages before the previous request are byte for byte unchanged" }
            check(now.second[settledBefore.index] == settledBefore.content.toString(Charsets.UTF_8)) { "turn $turn: the previous request renders as its settled form" }
        }
        previous = now
        history += ChatMessage("assistant", "Risposta $turn alla domanda: $question")
    }

    // A SHORT turn has no tail and no notes: nothing to settle.
    check(encode(listOf(ChatMessage("user", "Ciao"))).third == null) { "a SHORT turn renders the same before and after: no settled form" }

    // Notes of the turn (Work project guides) and the client-instruction wrapper are part of the volatile suffix or prefix of the latest request.
    val withNotes = encode(listOf(ChatMessage("user", questions[0])), parameters.copy(turnNotes = "Project files: a.txt"))
    check(withNotes.third!!.content.toString(Charsets.UTF_8) == questions[0]) { "turn notes are not part of the settled form" }
    val wrapped = encode(listOf(ChatMessage("user", questions[0])), parameters.copy(clientInstructions = "Be brief."))
    check(wrapped.third!!.content.toString(Charsets.UTF_8) == questions[0]) { "the client-instruction wrapper is not part of the settled form" }

    // A tool loop of the same run adds messages after the request: the index still names the request, not the last message.
    val loop = listOf(ChatMessage("user", questions[0]), ChatMessage("assistant", "Cerco."), ChatMessage("user", "Risultato: ok"))
    val looped = encode(loop)
    check(looped.third!!.index in 1..looped.second.lastIndex) { "the settled index stays inside the prompt" }
    check(looped.first[looped.third!!.index] == "user") { "the settled index names a user message" }

    // Templates with a fixed system prompt carry no system message: indexes shift by one.
    val fixed = encode(listOf(ChatMessage("user", questions[0])), fixed = true)
    check(fixed.first.first() == "user" && fixed.third!!.index == 0) { "a fixed-system template indexes its first message as 0" }
    println("Turn tail reuse checks passed: six turns repeat each other up to the previous request, which settles to the text as written")
}
