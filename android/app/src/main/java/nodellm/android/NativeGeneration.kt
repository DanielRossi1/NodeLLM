package nodellm.android

import nodellm.core.*
import nodellm.gateway.NativePrompt

private const val SUMMARY_TIMEOUT_NANOS = 120_000_000_000L

/**
 * One generation: prompt, rolling window and the native call. [lane] null runs the single-sequence path (the caller
 * holds the backend lock); true or false runs the master or a client lane of the parallel context, concurrently with
 * the other lanes (docs/continuous-batching.md). A client lane holds the plan's slot context, the master lane the whole context.
 */
internal fun NativeBackend.runGeneration(model: String, messages: List<ChatMessage>, parameters: GenerationParameters,
                                         cancelled: () -> Boolean, onText: (String) -> Unit, lane: Boolean?): GenerationOutcome {
    val loaded = checkNotNull(loadedModel?.takeIf { handle != 0L && it.id == model }) { "Model unavailable" }
    check(parameters.tools.isEmpty() || loaded.tools) { "Tool template is not supported" }
    val prompt = NativePrompt(systemPrompt,parameters,loaded.fixedSystemPrompt,loaded.toolProtocol, turnMessages = messages, harnessPrompt = harnessPrompt)
    // Offered tool names and the turn class only, never the user text: the log shows which capabilities each step had.
    android.util.Log.i("NodeLLM", "Generation ${prompt.diagnostic}")
    // A turn with images runs on the single sequence only: lanes, speculation and prefix snapshots never see image embeddings.
    check(!parallel.enabled || messages.none { it.images.isNotEmpty() }) { "Images are not available with parallel requests." }
    val limit = if (lane == false) parallel.slotContext else checkNotNull(loaded.contextSize) { "Model context size is unknown" }
    val tail = if (parameters.rollingContext) ContextTransport.tail(messages,maximumCharacters=maxOf(1,32000-parameters.clientInstructions.length)) else ContextTail(messages,0,0)
    val selection = try {
        if (parameters.rollingContext) RollingContext.fit(tail.messages,limit,parameters.maximumTokens,cancelled) { input ->
            val encoded = prompt.encode(input)
            // Image tokens come from the projector's own tokenization, the same chunks the generation evaluates.
            promptTokenIds(encoded.first,encoded.second,prompt.tools,prompt.thinking).size + vision.imageTokens(prompt.images(input))
        } else null
    } catch (error: IllegalStateException) {
        if (cancelled()) return GenerationOutcome(FinishReason.CANCELLED,0,0)
        throw error
    }
    var sent = selection?.messages ?: messages
    if (compactionEnabled && lane == null && !parallel.enabled && selection != null &&
        (selection.window.removedMessages > 0 || selection.window.transportRemovedMessages > 0)) {
        val dropped = messages.take(tail.removedMessages) + RollingContext.droppedMessages(tail.messages, selection.messages)
        val summary = if (dropped.isEmpty() || cancelled()) null else summarizeDropped(model, dropped, parameters, cancelled)
        if (!summary.isNullOrBlank()) {
            val compacted = listOf(RollingContext.compactionMessage(summary)) + sent
            sent = try {
                RollingContext.fit(compacted, limit, parameters.maximumTokens, cancelled) { input ->
                    val encodedFit = prompt.encode(input)
                    promptTokenIds(encodedFit.first, encodedFit.second, prompt.tools, prompt.thinking).size + vision.imageTokens(prompt.images(input))
                }.messages
            } catch (_: Exception) { sent }
        }
    }
    val encoded = prompt.encode(sent)
    val images = prompt.images(sent)
    check(images.isEmpty() || vision.ready) { "No vision projector is attached to the loaded model." }
    val raw = RawOutputRecord(); val started = System.nanoTime(); val session = if (lane == null) hints else null; val show = raw.tee(onText); val sink = TokenSink(cancelled, { text -> session?.onWork(); show(text) }) { captureMemory() }; android.util.Log.i("NodeLLM", "Generation ${prompt.diagnostic}")
    listOfNotNull(prompt.toolCallOpening?.let { "Tool calls disabled: ${prompt.callBanReason}" }, StructuredGrammarKind.describe(parameters)).forEach { android.util.Log.i("NodeLLM", it) }
    val request = NativeGenerateRequest.of(parameters, prompt.tools, prompt.thinking,
        ReasoningBudget.tokens(parameters.thinkingEffort,parameters.maximumTokens,prompt.weight,parameters.reasoningReserve,parameters.reasoningStage), prompt.toolCallOpening, images, prompt.settledTurn(sent))
    // The decode thread runs at display priority for the request and reports its cadence to the ADPF session (single-sequence path).
    val stats = try { BackgroundThreads.asDecodeThread {
        session?.begin(loadedStreaming)
        try { if (lane == null) generateNative(encoded.first,encoded.second,sink,request) else NativeBatchJni.nativeGenerateSlot(handle,encoded.first,encoded.second,sink,request,lane) } finally { session?.end() }
    }
    } catch (error: IllegalStateException) { android.util.Log.e("NodeLLM", "Native generation failed: ${error.message}", error); throw nativeGenerationFailure(error, parameters) }
    sink.finish(); captureMemory()
    check(stats.size == NATIVE_GENERATION_FIELDS)
    if (stats[3] > 0) android.util.Log.i("NodeLLM", "Prompt cache reused ${stats[3]} of ${stats[0]} prompt tokens")
    if (stats[4] == 1) android.util.Log.w("NodeLLM", "Prompt used the marker fallback")
    // The answer is already streamed: a count mismatch is a diagnostic, never a failure.
    if (selection != null && stats[2] != FinishReason.CANCELLED.ordinal) PromptTokenCheck.mismatch(selection.window.promptTokensAfter, stats[0])?.let { android.util.Log.w("NodeLLM", it) }
    return GenerationStepLog.report(prompt.weight, raw, started, GenerationOutcome(FinishReason.entries[stats[2]],stats[0],stats[1],selection?.window?.copy(transportRemovedMessages=tail.removedMessages,
        transportRemovedTurns=tail.removedTurns), stats[4] == 1, GenerationTimings(stats[5], stats[6], stats[7], stats[3], stats[8], stats[9], stats[10], stats[11], stats[12])))
}

/** Optional compaction: one short locked generation over the dropped turns only; any failure falls back to plain dropping. */
private fun NativeBackend.summarizeDropped(model: String, dropped: List<ChatMessage>, parameters: GenerationParameters, cancelled: () -> Boolean): String? {
    val joined = dropped.joinToString("\n") { "${it.role}: ${it.content}" }
    val transcript = if (joined.length <= 12_000) joined else joined.take(8_000) + "\n…\n" + joined.takeLast(4_000)
    if (transcript.isBlank() || cancelled()) return null
    val summaryParameters = parameters.copy(maximumTokens = 320, temperature = 0.0, thinkingEffort = "low", personalInstructions = "",
        tools = emptyList(), skillContext = "", rollingContext = false, clientInstructions = "", latestUserReply = "", turnNotes = "",
        visualOutputFormat = VisualOutputFormat.NONE, structuredGrammar = "", structuredGrammarKind = null, callsBlocked = false,
        reasoningReserve = 0, reasoningStage = ReasoningStage.FIRST)
    val out = StringBuilder()
    val summaryDeadline = System.nanoTime() + SUMMARY_TIMEOUT_NANOS
    val boundedCancelled = { cancelled() || System.nanoTime() > summaryDeadline }
    val outcome = runCatching { generateSummary(model, listOf(ChatMessage("user",
        "Summarize the following earlier conversation excerpt for continuity. Keep facts, decisions, names, numbers and open tasks; drop repetition. Reply with the summary only:\n\n$transcript")),
        summaryParameters, boundedCancelled) { out.append(it) } }.getOrNull() ?: return null
    if (cancelled() || outcome.reason == FinishReason.CANCELLED) return null
    return out.toString().trim().take(2000).takeIf { it.isNotBlank() }
}

/**
 * Turns on parallel lanes for the loaded model when [requested] > 1 and the plan fits the RAM [available] now (after the
 * weights loaded). A refused plan or a failed native setup leaves the single-sequence engine and records the reason.
 */
internal fun NativeBackend.planParallel(requested: Int, available: Long?): ParallelPlan {
    val loaded = loadedModel ?: return ParallelPlan(1, 0, 0)
    val descriptor = loaded.descriptor
    val plan = ParallelSlots.plan(requested, loaded.contextSize ?: 0, loadedStreaming, available) { tokens -> descriptor?.kvBytes(tokens, loadedKv) }
    if (!plan.enabled) return plan
    return try { NativeBatchJni.nativeConfigureParallel(handle, plan.clients, plan.slotContext); plan }
    catch (error: IllegalStateException) { android.util.Log.w("NodeLLM", "Parallel lanes refused: ${error.message}"); ParallelPlan(1, 0, 0, error.message) }
}
