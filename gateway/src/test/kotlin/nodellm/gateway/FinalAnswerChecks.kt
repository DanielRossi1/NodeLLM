package nodellm.gateway

import nodellm.core.*

/** Final answer of a run: a reply repeated across a stray closing marker is shown once, and other text is not collapsed. */
fun main() {
    val identity = Identity("master", "native", Role.MASTER, Scopes.user)
    val request = GenerationRequest(listOf(ChatMessage("user", "x")), null, GenerationParameters(16))
    val run = ConversationRun(identity, request, emptyList(), 8, 5000)
    val reply = "Ciao! Come posso aiutarti oggi?"
    val repeated = ConversationPresentation.finalAnswer(run, reply, "$reply\n</think>\n\n$reply")
    check(repeated == reply) { "repeated reply shown once, got: $repeated" }
    val distinct = ConversationPresentation.finalAnswer(run, "Altra risposta", "$reply\n</think>\n\nAltra risposta")
    check(distinct == "Altra risposta") { "different halves keep the turn text, got: $distinct" }
    println("Final answer checks passed: raw X</think>X yields X, distinct halves are not collapsed")
}
