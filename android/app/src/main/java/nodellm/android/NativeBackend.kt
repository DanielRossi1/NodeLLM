package nodellm.android

import nodellm.core.*
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.io.File
class NativeBackend : InferenceBackend {
    internal var handle = 0L; private set
    @Volatile private var model: ModelCapabilities? = null
    @Volatile var systemPrompt: String = DEFAULT_SYSTEM_PROMPT
    @Volatile var loadedThreads: Int = 0; internal set; @Volatile var loadedThreadsBatch: Int = 0; internal set
    @Volatile var loadedKvCache: KvCacheMode = KvCacheMode.F16; private set; @Volatile var loadedStreaming: Boolean = false; private set; @Volatile var loadedWeightsInRam: Boolean = false; private set
    @Volatile var loadedBatch: BatchSettings = BatchSettings(0, 0); private set
    /** Master diagnostic of the last load (see NativeLoadSummary); empty before the first load. */
    @Volatile var loadSummary: Map<String,Any?> = emptyMap(); private set; @Volatile var memorySnapshot: Map<String,Any?> = emptyMap(); private set
    internal val prefix = PrefixCacheSupport(this); private val waiters = InferenceWaiters() // a warm-up yields while requestWaiting()
    fun requestWaiting(): Boolean = waiters.waiting
    override val models: List<ModelCapabilities> get() = listOfNotNull(model); init { System.loadLibrary("nodellm") }

    @Synchronized fun load(file: File, name: String, contextSize: Int, threads: Int, sampling: SamplingSettings = SamplingSettings(), prompt: String = systemPrompt, cache: KvCacheMode = KvCacheMode.F16, streaming: Boolean = false, threadsBatch: Int = threads,
             batch: BatchSettings = BatchPlanning.resolve(0, 0, streaming), weightsInRam: Boolean = false) {
        val descriptor = ModelDescriptor.inspect(file)
        nodellm.core.KvFormatRules.unsupportedReason(descriptor, cache)?.let { throw IllegalArgumentException("KV cache $cache is not supported: $it") }
        CpuBackend.report["variant"] ?: throw IllegalStateException("CPU backend unavailable: ${CpuBackend.report["error"]}")
        // The resident engine is released before the new allocation, so both never coexist in RAM (see ModelSwap).
        close()
        val replacement = nativeLoad(file.absolutePath.toByteArray(), contextSize, threads, threadsBatch, cache.ggmlType, streaming, batch.batch, batch.microBatch, if (streaming) StreamingReserve.nativeBytes(descriptor, contextSize, cache) else 0L, weightsInRam)
        check(replacement != 0L) { "The runtime could not load the model: unsupported GGUF, excessive context size or insufficient RAM." }
        prefix.configure(replacement, file)
        val next = try {
            // The reasoning-prefix probe renders a system message, which fixed-system templates reject;
            // those templates end at the assistant header, so nothing is prefilled.
            val fixed = fixedSystem(replacement); val config = nativeConfiguration(replacement)
            val detection = ToolProtocols.detect(nativeTemplate(replacement), fixed)   // native when pinned or recognised, else the node's generic one
            ModelCapabilities(name,text="text" in descriptor.declaredInputs,tools=detection.protocol != null,toolProtocol=detection.protocol,descriptor=descriptor,toolDetection=detection,thinkingSupported=detection.thinkingSupported,
                defaultGeneration=sampling,contextSize=config[0],prefilledReasoning=!fixed && nativeReasoningPrefix(replacement,true),
                prefilledReasoningLow=!fixed && nativeReasoningPrefix(replacement,false),fixedSystemPrompt=fixed,kvCache=cache) to config[1]
        } catch (error: Exception) {
            nativeClose(replacement)
            val jinja = error.message?.substringAfter("Jinja Exception: ", "")?.trim()?.take(240)
            throw if (jinja.isNullOrEmpty()) error else IllegalStateException("Unsupported model chat template: $jinja", error)
        }
        handle = replacement; systemPrompt = prompt; model = next.first; loadedThreads = next.second; loadedThreadsBatch = threadsBatch
        loadedKvCache=cache; loadedStreaming=streaming; loadedWeightsInRam=weightsInRam && !streaming; loadedBatch=batch; captureMemory()
        loadSummary = nativeBatchSizes(handle).let { sizes -> NativeLoadSummary.capture(this, handle, LoadedRuntime(streaming, !streaming, sizes[0].toInt(), sizes[1].toInt(), next.first.contextSize ?: 0, weightsInRam && !streaming)) }
        prefetch.refresh(); NativeLoadSummary.log(name, prefetch.value)
    }

    override fun generate(model: String, messages: List<ChatMessage>, parameters: GenerationParameters,
                          cancelled: () -> Boolean, onText: (String) -> Unit): GenerationOutcome = try { waiters.counted(this) { generateLocked(model, messages, parameters, cancelled, onText) }.also { prefix.record(parameters, it) } } finally { prefetch.refresh() }
    /** Prefix warm-up only: not counted as a waiting request (it would stop itself), and it records no signature. */
    internal fun generateWarmUp(model: String, messages: List<ChatMessage>, parameters: GenerationParameters, cancelled: () -> Boolean) = try { generateLocked(model, messages, parameters, cancelled) {} } finally { prefetch.refresh() }
    @Synchronized private fun generateLocked(model: String, messages: List<ChatMessage>, parameters: GenerationParameters,
                          cancelled: () -> Boolean, onText: (String) -> Unit): GenerationOutcome {
        check(handle != 0L && this.model?.id == model) { "Model unavailable" }
        check(parameters.tools.isEmpty() || this.model?.tools == true) { "Tool template is not supported" }
        val prompt = NativePrompt(systemPrompt,parameters,this.model?.fixedSystemPrompt == true,this.model?.toolProtocol, turnMessages = messages)
        val tail = if (parameters.rollingContext) ContextTransport.tail(messages,maximumCharacters=maxOf(1,32000-parameters.clientInstructions.length)) else ContextTail(messages,0,0)
        val selection = try {
            if (parameters.rollingContext) RollingContext.fit(tail.messages,this.model!!.contextSize!!,parameters.maximumTokens,cancelled) { input ->
                val encoded = prompt.encode(input)
                nativePromptTokens(handle,encoded.first,encoded.second,prompt.tools,prompt.thinking).size
            } else null
        } catch (error: IllegalStateException) {
            if (cancelled()) return GenerationOutcome(FinishReason.CANCELLED,0,0)
            throw error
        }
        val encoded = prompt.encode(selection?.messages ?: messages)
        val raw = RawOutputRecord(); val started = System.nanoTime(); val sink = TokenSink(cancelled,raw.tee(onText),::captureMemory); android.util.Log.i("NodeLLM", "Generation ${prompt.diagnostic}")
        listOfNotNull(prompt.toolCallOpening?.let { "Tool calls disabled: ${prompt.callBanReason}" }, StructuredGrammarKind.describe(parameters)).forEach { android.util.Log.i("NodeLLM", it) }
        val request = NativeGenerateRequest.of(parameters, prompt.tools, prompt.thinking,
            ReasoningBudget.tokens(parameters.thinkingEffort,parameters.maximumTokens,prompt.weight,parameters.reasoningReserve,parameters.reasoningStage), prompt.toolCallOpening)
        val stats = try { nativeGenerate(handle,encoded.first,encoded.second,sink,request)
        } catch (error: IllegalStateException) { android.util.Log.e("NodeLLM", "Native generation failed: ${error.message}", error); throw nativeGenerationFailure(error, parameters) }
        sink.finish(); captureMemory()
        check(stats.size == NATIVE_GENERATION_FIELDS)
        if (stats[3] > 0) android.util.Log.i("NodeLLM", "Prompt cache reused ${stats[3]} of ${stats[0]} prompt tokens")
        if (stats[4] == 1) android.util.Log.w("NodeLLM", "Prompt used the marker fallback")
        if (selection != null && stats[2] != FinishReason.CANCELLED.ordinal) check(stats[0] == selection.window.promptTokensAfter)
        return GenerationStepLog.report(prompt.weight, raw, started, GenerationOutcome(FinishReason.entries[stats[2]],stats[0],stats[1],selection?.window?.copy(transportRemovedMessages=tail.removedMessages,
            transportRemovedTurns=tail.removedTurns), stats[4] == 1, GenerationTimings(stats[5], stats[6], stats[7], stats[3], stats[8], stats[9], stats[10], stats[11], stats[12])))
    }

    /** True when the template renders without a system message but rejects a custom one. */
    private fun fixedSystem(handle: Long): Boolean {
        fun renders(roles: List<String>) = runCatching { nativePromptTokens(handle, roles.map { it.toByteArray() }.toTypedArray(),
            roles.map { "Prova di sistema.".toByteArray() }.toTypedArray(), NativeToolSchema.json(emptyList()), true) }.isSuccess
        return !renders(listOf("system", "user")) && renders(listOf("user"))
    }

    /** Local regression probe; normal inference does not copy the logits tensor. */
    @Synchronized
    internal fun promptLogits(messages: List<ChatMessage>): FloatArray {
        check(handle != 0L)
        return nativePromptLogits(handle, (listOf("system") + messages.map { it.role }).map { it.toByteArray() }.toTypedArray(),
            (listOf(systemPrompt) + messages.map { it.content }).map { it.toByteArray() }.toTypedArray(), TokenSink({ false },{}))
    }

    /** Raw client text: no special-token parsing (see native/tokenize.cpp). Runs on the inference worker only. */
    override fun tokenize(model: String, text: String, addSpecial: Boolean): IntArray = waiters.counted(this) {
        check(handle != 0L && this.model?.id == model) { "Model unavailable" }
        nativeTokenize(handle, text.toByteArray(), addSpecial)
    }

    override fun detokenize(model: String, tokens: IntArray): String = waiters.counted(this) {
        check(handle != 0L && this.model?.id == model) { "Model unavailable" }
        try { String(nativeDetokenize(handle, tokens), Charsets.UTF_8) } catch (error: IllegalStateException) { throw if (error.message == "Token id outside the vocabulary") IllegalArgumentException("Token id outside the vocabulary.") else error }
    }

    override fun promptTokens(model: String, messages: List<ChatMessage>, parameters: GenerationParameters): IntArray = waiters.counted(this) {
        check(handle != 0L && this.model?.id == model) { "Model unavailable" }
        check(parameters.tools.isEmpty() || this.model?.tools == true) { "Tool template is not supported" }
        val prompt = NativePrompt(systemPrompt, parameters, this.model?.fixedSystemPrompt == true, this.model?.toolProtocol, turnMessages = messages)
        val encoded = prompt.encode(messages)
        nativePromptTokens(handle, encoded.first, encoded.second, prompt.tools, prompt.thinking)
    }

    @Synchronized
    override fun close() {
        if (handle != 0L) nativeClose(handle)
        handle = 0; model = null; memorySnapshot=emptyMap(); prefix.forget()
    }

    @Synchronized fun configureGeneration(sampling: SamplingSettings, prompt: String) {
        check(handle != 0L); systemPrompt = prompt; model = model?.copy(defaultGeneration=sampling)
    }
    companion object { const val DEFAULT_SYSTEM_PROMPT = NodeInstructions.DEFAULT }
    @Synchronized internal fun samplingProbe(topK: Int, minP: Float, penalty: Float, lastN: Int, repeated: Boolean) =
        nativeSamplingProbe(handle,topK,minP,penalty,lastN,repeated)
    private external fun nativeSamplingProbe(handle: Long,topK: Int,minP: Float,penalty: Float,lastN: Int,repeated: Boolean): Int
    @Synchronized internal fun tokenPieceProbe(text: String) = nativeTokenPieces(handle,text.toByteArray()).map { it.toString(Charsets.UTF_8) }
    private external fun nativeTokenPieces(handle: Long,text: ByteArray): Array<ByteArray>
    private external fun nativePromptTokens(handle: Long,roles: Array<ByteArray>,contents: Array<ByteArray>,tools: ByteArray,thinking: Boolean): IntArray
    private external fun nativeTokenize(handle: Long, text: ByteArray, addSpecial: Boolean): IntArray; private external fun nativeDetokenize(handle: Long, tokens: IntArray): ByteArray
    fun prefetchStats(): Map<String,Any?> = prefetch.value; private val prefetch = PrefetchCopy(this) { NativeLoadSummary.prefetch(if (handle != 0L) nativePrefetchStats(handle) else null) }
    private external fun nativePrefetchStats(handle: Long): LongArray
    private external fun nativeReasoningPrefix(handle: Long,thinking: Boolean): Boolean
    private external fun nativeConfiguration(handle: Long): IntArray
    private fun captureMemory() { memorySnapshot=runCatching { NativeMemory.view(nativeMemory(handle),loadedKvCache) + prefix.stats() }.getOrElse { emptyMap() } }
    private external fun nativeMemory(handle: Long): LongArray
    external fun nativeConfigurePrefixCache(handle: Long, directory: ByteArray, tag: ByteArray)
    external fun nativePrefixStats(handle: Long): LongArray?
    external fun nativeLoad(path: ByteArray, contextSize: Int, threads: Int, threadsBatch: Int, cache: Int, streaming: Boolean, batch: Int, microBatch: Int, streamingReserve: Long, weightsInRam: Boolean): Long
    external fun nativeBuffers(handle: Long): Array<String>?; external fun nativeLogLines(): Array<String>; external fun nativeBatchSizes(handle: Long): LongArray // [batch, ubatch] of the loaded context
    private external fun nativeGenerate(handle: Long, roles: Array<ByteArray>, contents: Array<ByteArray>, sink: TokenSink, request: NativeGenerateRequest): IntArray
    private external fun nativeTemplate(handle: Long): ByteArray
    private external fun nativePromptLogits(handle: Long, roles: Array<ByteArray>, contents: Array<ByteArray>, sink: TokenSink): FloatArray
    private external fun nativeClose(handle: Long)
}
