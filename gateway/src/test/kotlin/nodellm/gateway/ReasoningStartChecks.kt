package nodellm.gateway

import nodellm.core.*

/** The node tells clients whether a turn opens a reasoning block: the same switch as the prompt, on job and run payloads. */
private const val STANDARD_QUESTION = "Spiegami come funziona la fotosintesi clorofilliana nelle piante"

private fun turn(text: String, effort: String) =
    GenerationRequest(listOf(ChatMessage("user", text)), "fixture", GenerationParameters(thinkingEffort = effort))

fun main() {
    val models = listOf(ModelCapabilities("fixture", true, prefilledReasoning = true, prefilledReasoningLow = true))
    check(!ReasoningStart.prefilled(models, turn("Ciao", "medium"))) { "Ciao at medium must not open a reasoning block" }
    check(ReasoningStart.prefilled(models, turn(STANDARD_QUESTION, "medium"))) { "a STANDARD question at medium opens reasoning" }
    check(!ReasoningStart.prefilled(models, turn(STANDARD_QUESTION, "low"))) { "effort low never opens reasoning" }
    check(!ReasoningStart.prefilled(listOf(ModelCapabilities("fixture", true)), turn(STANDARD_QUESTION, "medium"))) { "no template prefix, no block" }
    check(!ReasoningStart.prefilled(emptyList(), turn(STANDARD_QUESTION, "medium"))) { "no model, no block" }

    val identity = Identity("reasoning-start", "native", Role.MASTER, Scopes.user)
    val backend = object : InferenceBackend {
        override val models = models
        override fun generate(model: String, messages: List<ChatMessage>, parameters: GenerationParameters,
                              cancelled: () -> Boolean, onText: (String) -> Unit) = GenerationOutcome(FinishReason.STOP, 1, 1)
        override fun close() {}
    }
    JobEngine(PriorityScheduler(QueuePolicy()), backend, { true }).use { jobs ->
        val greeting = jobs.admission(jobs.submit(identity, turn("Ciao", "medium")))
        check(greeting["reasoningPrefilled"] == false) { "job start for Ciao: $greeting" }
        val question = jobs.submit(identity, turn(STANDARD_QUESTION, "medium"))
        check(jobs.admission(question)["reasoningPrefilled"] == true) { "job start for a STANDARD question" }
        check(jobs.result(identity, question.id)?.get("reasoningPrefilled") == true) { "job status keeps the decision" }
        val low = jobs.submit(identity, turn(STANDARD_QUESTION, "low"))
        check(jobs.result(identity, low.id)?.get("reasoningPrefilled") == false) { "job status at effort low" }
    }

    val broker = ToolBroker(ToolPolicy(emptyMap()), object : ToolExecutor {
        override fun definitions() = emptyList<ToolDefinition>()
        override fun execute(tool: String, arguments: Map<String, String>, cancelled: () -> Boolean) = ToolExecution("")
    }, { true })
    JobEngine(PriorityScheduler(QueuePolicy()), backend, { true }).use { jobs ->
        ConversationEngine(jobs, broker, { true }, ConversationStore(), 5000).use { runs ->
            check(runs.submit(identity, turn("Ciao", "medium"), emptyList())["reasoningPrefilled"] == false) { "run start for Ciao" }
            check(runs.submit(identity, turn(STANDARD_QUESTION, "medium"), emptyList())["reasoningPrefilled"] == true) { "run start for a STANDARD question" }
        }
    }
    println("ReasoningStart checks passed: job and run payloads, Ciao/STANDARD/low")
}
