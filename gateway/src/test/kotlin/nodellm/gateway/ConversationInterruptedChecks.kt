package nodellm.gateway

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import nodellm.core.*

/** A model that streams [text] and then runs until it is stopped, so a stop always lands mid-generation. */
private fun <T> withStreamingRun(text: String, prefilled: Boolean = false, body: (ConversationEngine, Identity, String, ConversationStore) -> T): T {
    val scopes = setOf("inference:submit", "jobs:read", "jobs:cancel")
    val master = Identity("interrupt-master", "native", Role.MASTER, scopes)
    val streamed = CountDownLatch(1)
    val backend = object : InferenceBackend {
        override val models = listOf(ModelCapabilities("fixture", true, tools = true, toolProtocol = ToolProtocols.MINICPM_XML, prefilledReasoning = prefilled))
        override fun generate(model: String, messages: List<ChatMessage>, parameters: GenerationParameters,
                              cancelled: () -> Boolean, onText: (String) -> Unit): GenerationOutcome {
            if (text.isNotEmpty()) onText(text)
            streamed.countDown()
            while (!cancelled()) Thread.sleep(5)
            return GenerationOutcome(FinishReason.CANCELLED, 0, 0)
        }
        override fun close() = Unit
    }
    val jobs = JobEngine(PriorityScheduler(QueuePolicy()), backend, { true })
    val broker = ToolBroker(ToolPolicy(emptyMap()), object : ToolExecutor {
        override fun definitions() = emptyList<ToolDefinition>()
        override fun execute(tool: String, arguments: Map<String, String>, cancelled: () -> Boolean) = ToolExecution("")
    }, { true })
    val store = ConversationStore()
    val conversations = ConversationEngine(jobs, broker, { true }, store, 5000)
    try {
        val id = conversations.submit(master, GenerationRequest(listOf(ChatMessage("user", "Tell me a story")), "fixture", GenerationParameters(64, 0.0)), emptyList())["id"] as String
        check(streamed.await(10, TimeUnit.SECONDS)) { "the model started streaming" }
        awaitConversationCheck { (conversations.result(master, id) as Map<*, *>?)?.get("state") == "GENERATING" }
        return body(conversations, master, id, store)
    } finally { broker.close(); jobs.close() }
}

private fun stop(conversations: ConversationEngine, master: Identity, id: String): Map<*, *> {
    check(conversations.cancel(master, id)) { "the run is known" }
    awaitConversationCheck { (conversations.result(master, id) as Map<*, *>?)?.get("state") == "CANCELLED" }
    return conversations.result(master, id) as Map<*, *>
}

private fun assistantTurns(view: Map<*, *>) = (view["transcript"] as List<*>).filterIsInstance<ChatMessage>().filter { it.role == "assistant" }

/** Cancel after some tokens: the visible text so far is the answer, marked interrupted, stored, and part of the next turn's context. */
private fun stopKeepsStreamedText() = withStreamingRun("Once upon a time there was a small robot who") { conversations, master, id, store ->
    val view = stop(conversations, master, id)
    check(view["output"] == "Once upon a time there was a small robot who") { "kept text: ${view["output"]}" }
    check(view["interrupted"] == true) { "marked interrupted" }
    check(assistantTurns(view).single().content == "Once upon a time there was a small robot who") { "transcript carries the partial" }
    val saved = store.read(master.userId, id)!!
    check(saved.get("interrupted").asBoolean && saved.get("output").asString.startsWith("Once upon")) { "stored with the marker: $saved" }
    val next = conversations.previous(master, id)
    check(next.last().role == "assistant" && next.last().content.endsWith("robot who")) { "the next turn continues from the partial: $next" }
}

/** Cancel before any token: nothing is kept, no assistant message exists, the run is not continuable. */
private fun stopBeforeAnyTextKeepsNothing() = withStreamingRun("") { conversations, master, id, _ ->
    val view = stop(conversations, master, id)
    check((view["output"] as String).isEmpty() && view["interrupted"] != true) { "empty stop keeps nothing: $view" }
    check(assistantTurns(view).isEmpty()) { "no empty assistant message" }
    check(runCatching { conversations.previous(master, id) }.isFailure) { "an empty stop is not continued from" }
}

/** Cancel while a tool call is being written: the prose before it stays, the unfinished call is dropped, never kept as text. */
private fun stopMidToolCallDropsTheCall() = withStreamingRun("Let me run that.\n<function name=\"code.run\"><param name=\"code\">print(6 *") { conversations, master, id, _ ->
    val view = stop(conversations, master, id)
    check(view["output"] == "Let me run that.") { "prose kept, call dropped: ${view["output"]}" }
    check(assistantTurns(view).none { "<function" in it.content || "code.run" in it.content }) { "no call fragment in the transcript" }
    check((view["tools"] as List<*>).isEmpty() && view["calls"] == 0) { "nothing was executed" }
}

/** A stop inside reasoning keeps no answer; once the answer started, reasoning stays in its own field. */
private fun stopKeepsReasoningSeparate() {
    withStreamingRun("<think>I should plan the story first") { conversations, master, id, _ ->
        val view = stop(conversations, master, id)
        check((view["output"] as String).isEmpty() && assistantTurns(view).isEmpty()) { "reasoning alone is not an answer: $view" }
    }
    withStreamingRun("<think>plan</think>The robot woke") { conversations, master, id, _ ->
        val view = stop(conversations, master, id)
        check(view["output"] == "The robot woke") { "answer without reasoning: ${view["output"]}" }
        check((view["reasoning"] as List<*>) == listOf("plan")) { "reasoning kept apart: ${view["reasoning"]}" }
    }
}

private fun interruptedRun() = ConversationRun(Identity("interrupt-user", "native", Role.MASTER, emptySet()),
    GenerationRequest(listOf(ChatMessage("user", "Tell me a story")), "fixture", GenerationParameters(64, 0.0)), emptyList(), 8, 5000)

/** A stale partial (its turn completed before the stop landed) is not appended a second time; the live turn's partial is kept. */
private fun staleTurnIsNotKeptTwice() {
    val run = interruptedRun()
    run.activeJob = "job-2"
    check(!InterruptedTurn.keepStreamed(run, "job-1", "Once upon a time")) { "a turn that is no longer active keeps nothing" }
    check(run.output.isEmpty() && run.transcript.none { it.role == "assistant" } && !run.interrupted) { "nothing was added" }
    run.activeJob = null
    check(!InterruptedTurn.keepStreamed(run, "job-1", "Once upon a time")) { "a completed turn keeps nothing" }
    run.activeJob = "job-2"
    check(InterruptedTurn.keepStreamed(run, "job-2", "Once upon a time") && run.output == "Once upon a time") { "the active turn is kept" }
}

/** A stopped run never shows a correction draft as its answer: it would look continuable while the run is not. */
private fun draftFallbackOnlyWhenFailed() {
    fun corrected() = interruptedRun().also { it.responseCorrections = 1; it.transcript += ChatMessage("assistant", "Draft answer"); it.transcript += ChatMessage("user", "fix it") }
    val stopped = corrected().also { InterruptedTurn.draftFallback(it, stopped = true) }
    check(stopped.output.isEmpty()) { "stopped: no draft shown: ${stopped.output}" }
    check(!InterruptedTurn.continuable("CANCELLED", stopped.interrupted)) { "and not continuable" }
    val failed = corrected().also { InterruptedTurn.draftFallback(it, stopped = false) }
    check(failed.output == "Draft answer") { "failed: the draft is shown: ${failed.output}" }
}

/** A template that pre-opens the reasoning block never shows the reasoning as visible text before the closing marker arrives (it would be read aloud). */
private fun prefilledReasoningIsNotVisible() {
    check(InterruptedTurn.visible("Devo prima capire la domanda. Poi rispondo con calma.", prefilled = true).isEmpty()) { "an unclosed prefilled block is reasoning only" }
    check(InterruptedTurn.visible("Ragiono.</think>Ecco la risposta.", prefilled = true) == "Ecco la risposta.") { "text after the closing marker is the answer" }
    check(InterruptedTurn.visible("Ecco la risposta diretta.", prefilled = false) == "Ecco la risposta diretta.") { "without a pre-opened block the text is the answer" }
    check(InterruptedTurn.visible("Ragiono.</think>Ecco <tool_call>{\"name\":\"x\"", prefilled = true) == "Ecco") { "call markup is cut after the reasoning" }
    val run = interruptedRun().also { it.reasoningPrefilled = true; it.activeJob = "job-1" }
    check(!InterruptedTurn.keepStreamed(run, "job-1", "Sto ancora ragionando.") && run.output.isEmpty() && !run.interrupted) { "a stop inside a prefilled reasoning block keeps no answer" }
    withStreamingRun("Sto ancora ragionando sul problema.", prefilled = true) { conversations, master, id, _ ->
        check(conversations.visibleSoFar(master, id)?.visible == "") { "reasoning is not spoken: ${conversations.visibleSoFar(master, id)}" }
        check(stop(conversations, master, id)["output"] == "") { "and not kept as the answer" }
    }
    withStreamingRun("Ragiono.</think>Ecco la prima parte.", prefilled = true) { conversations, master, id, _ ->
        val live = conversations.visibleSoFar(master, id)!!
        check(live.visible == "Ecco la prima parte." && live.turn.isNotEmpty()) { "the answer is visible after the closing marker: $live" }
    }
}

/** The text of a turn is withheld once the run corrects or re-prompts the model: it is a draft that the final answer may replace. */
private fun correctionWithholdsSpeech() {
    val run = interruptedRun()
    check(!run.correcting()) { "a fresh run is not correcting" }
    run.progress.planReprompts = 1
    check(run.correcting()) { "a plan re-prompt" }
    run.progress.planReprompts = 0; run.progress.finalCorrections = 1
    check(run.correcting()) { "a final correction" }
    run.progress.finalCorrections = 0; run.responseCorrections = 1
    check(run.correcting()) { "a format correction" }
    run.responseCorrections = 0; run.progress.reasoningResumes = 1
    check(run.correcting()) { "a reasoning resume" }
}

fun conversationInterruptedChecks() {
    prefilledReasoningIsNotVisible()
    correctionWithholdsSpeech()
    staleTurnIsNotKeptTwice()
    draftFallbackOnlyWhenFailed()
    stopKeepsStreamedText()
    stopBeforeAnyTextKeepsNothing()
    stopMidToolCallDropsTheCall()
    stopKeepsReasoningSeparate()
    println("ConversationInterruptedChecks passed")
}

fun main() = conversationInterruptedChecks()
