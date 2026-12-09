package nodellm.android

import nodellm.core.AutomaticLimits
import nodellm.core.KvFormat
import nodellm.core.KvFormatFilter
import nodellm.core.LoadPlanner
import nodellm.core.ModelDescriptor
import java.io.File
private val MODEL_FILE = Regex("model-[a-f0-9-]+\\.gguf")

class ModelStorage(internal val node: NodeRuntime) {
    internal val directory = File(node.context.filesDir, "models")
    val registry = nodellm.core.ModelRegistry(directory)
    private val swap = nodellm.core.ModelSwap<String>(release = { node.backend.close() })
    private val selection = ModelSelection(node)
    /** Unconfigured models size context and output from free RAM; the stored numbers only seed the editor. */
    fun fallbackPreset() = nodellm.core.ModelPreset(node.contextSize,node.threads,
        node.preferences.getString("system-prompt", null) ?: NativeBackend.DEFAULT_SYSTEM_PROMPT,
        nodellm.core.SamplingSettings(maximumTokens=minOf(512,node.contextSize-1)),automatic=true,automaticThreads=node.preferences.getInt("threads",-1) < 0)
    /** Effective decode/prompt thread counts for model [id]: automatic presets use the stored tuning result when one matches this device. */
    fun threadsOf(id: String, preset: nodellm.core.ModelPreset): nodellm.core.ThreadSettings = (if (preset.automaticThreads) node.tuning.tunedThreads(id) else null)
        ?: nodellm.core.ThreadPlanning.resolve(preset.automaticThreads, preset.threads, preset.batchThreads, node.cpuTopology)
    private fun memoryInfo() = android.app.ActivityManager.MemoryInfo().also { node.context.getSystemService(android.app.ActivityManager::class.java).getMemoryInfo(it) }
    fun availableRam(): Long = memoryInfo().availMem
    /** Device total RAM: the resident budget is a share of it (ResidentBudget). */
    fun totalRam(): Long = memoryInfo().totalMem
    /** Limits a load of [id] would get now: credits the engine it replaces (F16 KV is resident after first use). */
    /** The resident engine as the planners credit it (its KV, and its weights when [id] replaces it); null when nothing is loaded. */
    internal fun loadedEngine(id: String, active: nodellm.core.LocalModel? = activeRecord()): AutomaticLimits.Loaded? {
        if (node.backend.models.isEmpty()) return null
        val snapshot = node.backend.memorySnapshot; val kv = (snapshot["kvBufferBytes"] as? Number)?.toLong() ?: 0L
        val measured = ((snapshot["weightsBufferBytes"] as? Number) ?: (snapshot["modelTensorBytes"] as? Number))?.toLong()?.takeIf { it > 0 }
        val weights = if (node.backend.loadedStreaming) 0L else measured ?: active?.descriptor?.bytes ?: 0L
        return AutomaticLimits.Loaded(active?.id == id, kv, snapshot["cacheInitialized"] == true || node.backend.loadedKv != KvFormat.F16, weights)
    }
    fun preset(id: String): nodellm.core.ModelPreset {
        val model = registry.get(id); val defaults = fallbackPreset()
        // A GGUF declaring less than the minimum context stays listed; its load is refused with a clear reason.
        val context = minOf(defaults.contextSize.toLong(),model.descriptor.contextLength ?: defaults.contextSize.toLong()).coerceAtLeast(128L).toInt()
        return node.modelPresets.get(id,defaults.copy(contextSize=context,generation=defaults.generation.copy(maximumTokens=minOf(defaults.generation.maximumTokens,context-1)))).let {
            it.copy(systemPrompt=nodellm.core.NodeInstructions.effective(it.systemPrompt))
        }
    }
    @Synchronized fun savePreset(id: String, preset: nodellm.core.ModelPreset) {
        val descriptor = nodellm.core.ModelDescriptor.inspect(registry.file(id))
        require(descriptor.contextLength == null || preset.contextSize <= descriptor.contextLength) { "Context exceeds the limit declared by the model" }
        if (activeId() == id && node.backend.models.isNotEmpty()) node.operations.requireIdle(insideModelTask = true)
        if (activeId() == id && node.backend.models.isNotEmpty()) node.engine.reconfigure {
            node.modelPresets.save(id,preset)
            val context = node.backend.models.firstOrNull()?.contextSize
            val generation = if (preset.automatic && context != null) preset.generation.copy(maximumTokens=maxOf(1,context/2)) else preset.generation
            val threads = threadsOf(id, preset)
            if ((preset.automatic || context == preset.contextSize) && node.backend.loadedThreads == threads.decode && node.backend.loadedThreadsBatch == threads.batch && node.backend.loadedKv==preset.kvFormat && node.backend.loadedStreaming==preset.streaming && node.backend.loadedWeightsInRam==preset.weightsInRam && node.backend.loadedBatch==preset.batchFor(preset.streaming)) node.backend.configureGeneration(generation,preset.systemPrompt)
        } else node.modelPresets.save(id,preset)
        node.notifyUi()
    }
    /** Warning after the last load attempt when its RAM estimate said the smallest automatic context may not fit; null otherwise. */
    @Volatile var loadNotice: String? = null; internal set
    /**
     * Plans a load of [id]. The pre-release plan refuses an impossible target before the resident engine is released;
     * the returned load plans again with the RAM measured after the release, and its refusal restores the previous model.
     */
    private fun plannedLoad(id: String): () -> Unit {
        val model = registry.get(id); val preset = preset(id)
        require((model.descriptor.contextLength ?: Long.MAX_VALUE) >= 128) { "This model declares a context length below 128 tokens and cannot be loaded." }
        // A saved KV format the model no longer supports falls back for this load only; the saved value stays.
        val format = KvFormatFilter.effective(preset.kvFormat, model.descriptor, preset.contextSize, availableRam(), totalRam())
        format.reason?.let { android.util.Log.w("NodeLLM", "$it; loading ${format.format.label} for this load only") }
        fun plan(loaded: AutomaticLimits.Loaded?) = nodellm.core.ContextChoice.withReservedOutput(LoadPlanner.plan(model.descriptor, format.format, availableRam(), totalRam(), loaded,
            preset.automatic, preset.contextSize, preset.streaming), node.fixedPrompt(preset, id, count = false).tokens)
        val before = plan(loadedEngine(id))
        android.util.Log.i("NodeLLM", "load ${model.displayName}: planned ${before.context} tokens, streamed=${before.streamed} before release")
        val threads = threadsOf(id, preset)
        return { loadNotice = null
            val now = plan(null)
            val batch = preset.batchFor(now.streamed) // the planner may stream a preset saved as resident
            android.util.Log.i("NodeLLM", "load ${model.displayName}: ${now.context} tokens, streamed=${now.streamed}, batch=${batch.batch}/${batch.microBatch}, ${availableRam() shr 20} MiB free after release")
            check(node.loadMarker.begin(model.fileName, System.currentTimeMillis())) { "Could not record the model load; nothing was loaded." }
            try {
                val decision = node.gpu.load(model.sha256, node.gpu.limit(preset, format.format, now.streamed)) { device -> node.backend.load(registry.file(id),model.displayName,now.context,threads.decode,
                    now.maximumTokens?.let { preset.generation.copy(maximumTokens=it) } ?: preset.generation,preset.systemPrompt,format.format.key,now.streamed,threads.batch,batch,preset.weightsInRam,device,valueCache=format.format.value) }
                node.backend.enableParallel(if (decision.device == nodellm.core.InferenceDevice.GPU) 1 else ParallelRequestsSetting.read(node.preferences), availableRam()) // docs/continuous-batching.md
                node.loadMarker.clearInterruptions() // a finished load ends the run of interruptions; a failed write keeps the guard stricter
            } finally { node.loadMarker.end() }
            loadNotice = now.notice
            // The warm-up is marked first: a thread sweep started for this load waits for it (TuningGate "warm-up").
            node.prefixWarmup.afterLoad()
            if (preset.automaticThreads && node.backend.loadedDevice == nodellm.core.InferenceDevice.CPU) node.tuning.afterLoad(id) // thread sweeps time the CPU
        }
    }
    /** Returns false when no imported model is available to load. */
    @Synchronized
    fun restore(): Boolean {
        val file = currentFile() ?: return false
        if (!file.isFile) return false
        val name = node.preferences.getString("model-name", null) ?: file.name
        val entry = registry.byFile(file.name) ?: registry.register(file, name)
        val verdict = interruptedLoadVerdict(file.name, node.loadMarker, node.exitHistory)
        if (verdict?.skipsLoad == true) {
            // A load of this file did not finish and the verdict forbids loading it again without the master's choice.
            loadNotice = verdict.notice
            android.util.Log.w("NodeLLM", "restore skipped ${file.name}: ${verdict.name}")
            return false
        }
        if (verdict != null) android.util.Log.i("NodeLLM", "restore retries ${file.name}: the interrupted load was not caused by memory")
        node.operations.requireIdle(insideModelTask = true)
        node.engine.reconfigure { swap.replace(entry.id, null, ::plannedLoad); node.remembered.remember(entry.fileName) }
        return true
    }

    fun activeRecord(): nodellm.core.LocalModel? = currentFile()?.let { registry.byFile(it.name) }
    fun activeId(): String? = activeRecord()?.id
    /** The choice is stored only after the new model loaded; when storing it fails, the previous model and choice come back. */
    @Synchronized fun load(id: String) {
        node.operations.requireIdle(insideModelTask = true)
        val model = registry.get(id)
        node.engine.reconfigure {
            val previous = activeId()?.let { registry.get(it) }
            val rememberedBefore = node.remembered.fileName()
            swap.replace(id, previous?.id, ::plannedLoad)
            if (selection.store(model)) return@reconfigure
            // The new model is resident but its choice was not stored: the previous model is loaded again, and the choice follows it.
            val restored = if (previous == null) { node.backend.close(); false } else runCatching { swap.replace(previous.id, null, ::plannedLoad) }.isSuccess
            val choiceRestored = selection.restore(previous.takeIf { restored }, rememberedBefore, model)
            error(when {
                !restored -> "Selection was not saved: no model is loaded; choose a model again."
                choiceRestored -> "Selection was not saved: the previous model was restored"
                else -> "Selection was not saved and the previous model was restored, but the stored choice could not be rewritten; choose the model again."
            })
        }
    }
    @Synchronized fun unload() {
        node.operations.requireIdle()
        node.engine.reconfigure {
            check(node.preferences.edit().remove("model-file").remove("model-name").commit())
            node.backend.close()
        }
    }
    @Synchronized fun remove(id: String) {
        check(id != activeId()) { "Unload the model from memory first" }
        registry.list().find { it.id == id }?.let { node.remembered.forget(it.fileName) }
        registry.remove(id); node.modelPresets.remove(id)
    }
    private fun currentFile(): File? {
        val name = node.preferences.getString("model-file", null) ?: return null
        require(name.matches(MODEL_FILE)) { "Invalid model path" }
        return File(directory, name)
    }
}
