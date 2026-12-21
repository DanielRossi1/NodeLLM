package nodellm.android

import nodellm.core.*
import nodellm.gateway.NativePrompt
import java.io.File
class NativeBackend : InferenceBackend {
    @Volatile internal var handle = 0L; private set
    /** Identity of the loaded engine instance, replaced atomically at every load and close (x10 p-android 1.4: tuner stamp). */
    @Volatile private var identity = LoadStamp(null, 0L, 0L)
    private var epochCounter = 0L
    fun stamp(): LoadStamp = identity
    /** ADPF hint session of the single-sequence path; set by the runtime, null on host and in tests. */
    @Volatile internal var hints: AdpfHints? = null
    @Volatile private var model: ModelCapabilities? = null
    @Volatile var systemPrompt: String = DEFAULT_SYSTEM_PROMPT
    /** Master-editable general harness (Settings); the factory text remains the reset default. Optional summary compaction is off by default. */
    @Volatile var harnessPrompt: String = NodeInstructions.HARNESS; @Volatile var compactionEnabled: Boolean = false
    @Volatile var loadedThreads: Int = 0; internal set; @Volatile var loadedThreadsBatch: Int = 0; internal set
    @Volatile var loadedKvCache: KvCacheMode = KvCacheMode.F16; private set; @Volatile var loadedValueCache: KvCacheMode = KvCacheMode.F16; private set; @Volatile var loadedStreaming: Boolean = false; private set; @Volatile var loadedWeightsInRam: Boolean = false; private set
    @Volatile var loadedBatch: BatchSettings = BatchSettings(0, 0); private set; @Volatile var loadedDevice: InferenceDevice = InferenceDevice.CPU; private set
    /** K and V precisions of the loaded context. */
    val loadedKv: KvFormat get() = KvFormat(loadedKvCache, loadedValueCache)
    /** Master diagnostic of the last load (see NativeLoadSummary); empty before the first load. */
    @Volatile var loadSummary: Map<String,Any?> = emptyMap(); private set; @Volatile var memorySnapshot: Map<String,Any?> = emptyMap(); private set
    internal val prefix = PrefixCacheSupport(this); internal val vision = VisionRuntime(this); private val waiters = InferenceWaiters() // a warm-up yields while requestWaiting()
    fun requestWaiting(): Boolean = waiters.waiting
    override val models: List<ModelCapabilities> get() = listOfNotNull(model); init { System.loadLibrary("nodellm") }
    // MTP drafts stay off until the verify cost model is refit on the device (docs/decode-speed.md §8).
    @Synchronized fun load(file: File, name: String, contextSize: Int, threads: Int, sampling: SamplingSettings = SamplingSettings(), prompt: String = systemPrompt, cache: KvCacheMode = KvCacheMode.F16, streaming: Boolean = false, threadsBatch: Int = threads,
             batch: BatchSettings = BatchPlanning.resolve(0, 0, streaming), weightsInRam: Boolean = false, device: InferenceDevice = InferenceDevice.CPU, valueCache: KvCacheMode = cache, flashMemoryGuard: Boolean = false, mtpDrafts: Boolean = false) {
        val descriptor = ModelDescriptor.inspect(file); val kv = KvFormat(cache, valueCache)
        nodellm.core.KvFormatRules.unsupportedReason(descriptor, kv)?.let { throw IllegalArgumentException("KV cache ${kv.label} is not supported: $it") }
        CpuBackend.report["variant"] ?: throw IllegalStateException("CPU backend unavailable: ${CpuBackend.report["error"]}")
        // The resident engine is released before the new allocation, so both never coexist in RAM (see ModelSwap).
        close(); android.util.Log.i("NodeLLM", "Engine load: context=$contextSize threads=$threads streaming=$streaming")
        val replacement = nativeLoad(NativeLoadRequest(file.absolutePath.toByteArray(), contextSize, threads, threadsBatch, kv, batch.batch, batch.microBatch, streaming, if (streaming) StreamingReserve.nativeBytes(descriptor, contextSize, kv, memAvailable()) else 0L, weightsInRam, device == InferenceDevice.GPU, flashMemoryGuard, mtpDrafts))
        check(replacement != 0L) { "The runtime could not load the model: unsupported GGUF, excessive context size or insufficient RAM." }
        val next = try {
            prefix.configure(replacement, file)   // inside the try: a failure here closes the new engine instead of leaking it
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
        handle = replacement; identity = LoadStamp(next.first.id, replacement, ++epochCounter); systemPrompt = prompt; model = next.first; loadedThreads = next.second; loadedThreadsBatch = threadsBatch
        loadedDevice=device; loadedKvCache=cache; loadedValueCache=valueCache; loadedStreaming=streaming; loadedWeightsInRam=weightsInRam && !streaming; loadedBatch=batch; captureMemory()
        loadSummary = nativeBatchSizes(handle).let { sizes -> NativeLoadSummary.capture(this, handle, LoadedRuntime(streaming, !streaming, sizes[0].toInt(), sizes[1].toInt(), next.first.contextSize ?: 0, weightsInRam && !streaming)) }
        prefetch.refresh(); NativeLoadSummary.log(name, prefetch.value)
    }

    override fun generate(model: String, messages: List<ChatMessage>, parameters: GenerationParameters,
                          cancelled: () -> Boolean, onText: (String) -> Unit): GenerationOutcome = try { waiters.counted(this) { generateLocked(model, messages, parameters, cancelled, onText) }.also { prefix.record(parameters, it) } } finally { prefetch.refresh() }
    /** Prefix warm-up only: not counted as a waiting request (it would stop itself), and it records no signature. */
    internal fun generateWarmUp(model: String, messages: List<ChatMessage>, parameters: GenerationParameters, cancelled: () -> Boolean) =
        if (parallel.enabled) GenerationOutcome(FinishReason.CANCELLED, 0, 0) // lanes keep no prefix snapshots
        else try { generateLocked(model, messages, parameters, cancelled) {} } finally { prefetch.refresh() }
    /** Compaction summary only: locked like a warm-up, but its text goes to [onText] and no signature is recorded. */
    internal fun generateSummary(model: String, messages: List<ChatMessage>, parameters: GenerationParameters, cancelled: () -> Boolean, onText: (String) -> Unit): GenerationOutcome =
        if (parallel.enabled) GenerationOutcome(FinishReason.CANCELLED, 0, 0) else try { generateLocked(model, messages, parameters, cancelled, onText) } finally { prefetch.refresh() }
    @Synchronized private fun generateLocked(model: String, messages: List<ChatMessage>, parameters: GenerationParameters,
                          cancelled: () -> Boolean, onText: (String) -> Unit): GenerationOutcome = runGeneration(model, messages, parameters, cancelled, onText, null)
    /** Parallel lanes run without the backend lock: the native step group serializes the context (docs/continuous-batching.md). */
    override fun generateInLane(master: Boolean, model: String, messages: List<ChatMessage>, parameters: GenerationParameters, cancelled: () -> Boolean, onText: (String) -> Unit): GenerationOutcome =
        if (!parallel.enabled) generate(model, messages, parameters, cancelled, onText)
        else try { lanes.enter { runGeneration(model, messages, parameters, { lanes.draining || cancelled() }, onText, master) }.also { if (it.reason == FinishReason.CANCELLED && lanes.draining && !cancelled()) throw GenerationPreempted() } } finally { prefetch.refresh() } // not under the backend monitor; close() waits for the lane
    /** Lanes in flight: [close] asks them to stop and waits for them before the native engine is deleted. */
    private val lanes = LaneGate()
    /** Parallel lanes of the loaded model (planParallel); one client lane means the single-sequence engine. */
    @Volatile var parallel: ParallelPlan = ParallelPlan(1, 0, 0); private set
    override val parallelSlots: Int get() = parallel.clients
    @Synchronized fun enableParallel(requested: Int, available: Long?) { check(handle != 0L); parallel = planParallel(requested, available); captureMemory() }
    internal val loadedModel: ModelCapabilities? get() = model
    internal fun promptTokenIds(roles: Array<ByteArray>, contents: Array<ByteArray>, tools: ByteArray, thinking: Boolean) = nativePromptTokens(handle, roles, contents, tools, thinking)
    internal fun generateNative(roles: Array<ByteArray>, contents: Array<ByteArray>, sink: TokenSink, request: NativeGenerateRequest) = nativeGenerate(handle, roles, contents, sink, request)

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
        val prompt = NativePrompt(systemPrompt, parameters, this.model?.fixedSystemPrompt == true, this.model?.toolProtocol, turnMessages = messages, harnessPrompt = harnessPrompt)
        val encoded = prompt.encode(messages)
        nativePromptTokens(handle, encoded.first, encoded.second, prompt.tools, prompt.thinking)
    }

    @Synchronized
    override fun close() {
        android.util.Log.i("NodeLLM", "Engine release: wasLoaded=${handle != 0L}")
        lanes.drain(LANE_DRAIN_MILLIS) {   // no lane can use the engine while it is deleted; a lane that never stops keeps it loaded
            if (handle != 0L) nativeClose(handle)
            handle = 0; identity = LoadStamp(null, 0L, ++epochCounter); model = null; loadedDevice = InferenceDevice.CPU; parallel = ParallelPlan(1, 0, 0); memorySnapshot=emptyMap(); prefix.forget(); vision.forget()
        }
    }

    @Synchronized fun configureGeneration(sampling: SamplingSettings, prompt: String) {
        check(handle != 0L); systemPrompt = prompt; model = model?.copy(defaultGeneration=sampling)
    }
    companion object { const val DEFAULT_SYSTEM_PROMPT = NodeInstructions.DEFAULT; private const val LANE_DRAIN_MILLIS = 15_000L }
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
    internal fun captureMemory() { memorySnapshot=runCatching { NativeMemory.view(nativeMemory(handle),loadedKvCache,loadedValueCache) + mapOf("kvResidentBytes" to nativeKvResident(handle)) + prefix.stats() + NativeBatchJni.view(NativeBatchJni.nativeParallelStats(handle), parallel.reason) }.getOrElse { emptyMap() } }
    private external fun nativeMemory(handle: Long): LongArray
    private external fun nativeKvResident(handle: Long): Long
    /** True once the inference context exists (F16 contexts are created lazily by the first request or benchmark). Under the backend lock. */
    internal fun contextAllocated(): Boolean = handle != 0L && runCatching { nativeMemory(handle)[5] == 1L }.getOrDefault(false)
    /** Gives memory back at [level]; false when nothing is loaded or the runtime lacks the trim entry point. See NativeRuntimeJni. */
    @Synchronized fun trim(level: TrimLevel): Boolean = (handle != 0L && NativeRuntimeJni.trim(handle, level)).also { captureMemory() }
    external fun nativeConfigurePrefixCache(handle: Long, directory: ByteArray, tag: ByteArray)
    external fun nativeRemovePrefixFiles(directory: ByteArray, tag: ByteArray): Int
    external fun nativePrefixStats(handle: Long): LongArray?
    private external fun nativeLoad(request: NativeLoadRequest): Long
    external fun nativeBuffers(handle: Long): Array<String>?; external fun nativeLogLines(): Array<String>; external fun nativeBatchSizes(handle: Long): LongArray // [batch, ubatch] of the loaded context
    private external fun nativeGenerate(handle: Long, roles: Array<ByteArray>, contents: Array<ByteArray>, sink: TokenSink, request: NativeGenerateRequest): IntArray
    private external fun nativeTemplate(handle: Long): ByteArray
    private external fun nativePromptLogits(handle: Long, roles: Array<ByteArray>, contents: Array<ByteArray>, sink: TokenSink): FloatArray
    private external fun nativeClose(handle: Long)
}
