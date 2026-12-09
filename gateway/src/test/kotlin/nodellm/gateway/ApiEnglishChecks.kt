package nodellm.gateway

import nodellm.core.*

/** Regression: API error messages are English (the scope error was Italian); the error code is unchanged. */
fun main() {
    val backend = object : InferenceBackend {
        override val models = listOf(ModelCapabilities("english-test", true, contextSize = 128))
        override fun generate(model: String, messages: List<ChatMessage>, parameters: GenerationParameters,
                              cancelled: () -> Boolean, onText: (String) -> Unit) = GenerationOutcome(FinishReason.STOP, 0, 0)
        override fun close() = Unit
    }
    JobEngine(PriorityScheduler(QueuePolicy()), backend).use { engine ->
        val keys = KeyRegistry(); val master = Identity("master", "native", Role.MASTER, Scopes.user)
        val key = keys.issue(master, Channel.NATIVE, "narrow-client", setOf("inference:submit"))
        val gateway = Gateway(keys, engine, limiter = RequestRateLimiter.unlimited())
        val reply = gateway.dispatch("POST", "/v1/chat/completions", "Bearer ${key.secret}", "application/json", "{}".toByteArray())
        check(reply.status == 403 && reply.body.contains("SCOPE_REQUIRED")) { reply.body }
        check(reply.body.contains("scopes") && !reply.body.contains("Sono richiesti")) { "the scope message must be English: ${reply.body}" }
    }
    // Model- and user-visible strings in production sources stay English; these files detect Italian in model output on purpose.
    val intentional = setOf("ClaimTestLexicon", "ConversationClaims", "QuestionPresentation", "PlanAnnouncement", "RequestLexicon", "ShortTurnLexicon", "AttachmentContext", "ArgumentType")
    val italian = Regex("\"[^\"]*\\b(Ricerca annullata|Istruzioni del client|Richiesta dell|Skills disponibili|Impossibile|Nessun risultato|Riprova)\\b")
    val offenders = listOf("android/app/src/main", "core/src/main", "gateway/src/main").flatMap { root ->
        java.io.File(root).also { check(it.isDirectory) { "run from the repository root: $root" } }.walkTopDown().filter { it.extension == "kt" && it.nameWithoutExtension !in intentional }
            .filter { file -> file.readLines().any { italian.containsMatchIn(it) } }.map { it.path }.toList()
    }
    check(offenders.isEmpty()) { "Italian user- or model-visible text in $offenders" }
    println("API English message checks passed")
}
