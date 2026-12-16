package nodellm.android

import nodellm.core.AutomaticLimits
import nodellm.core.KvFormat
import java.io.File
private val MODEL_FILE = Regex("model-[a-f0-9-]+\\.gguf")

class ModelStorage(internal val node: NodeRuntime) {
    internal val directory = File(node.context.filesDir, "models")
    val registry = nodellm.core.ModelRegistry(directory)
    val projectors = nodellm.core.ProjectorLinks(directory)
    internal val vision = VisionNode(node)
    private val swap = nodellm.core.ModelSwap<String>(release = { node.backend.close(); node.diffusionBackend.close() })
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
    /** Buffers a release of the loaded engine frees besides its weights: the written (resident) share of the lazily committed KV
     *  ([AutomaticLimits.Loaded.releasableKv]) plus the compute buffer, which is committed in full once the first decode ran (measured on the phone:
     *  a release returned weights + compute + written KV, 1509 MiB for Qwen3.5-2B). */
    internal fun releasableKv(snapshot: Map<String, Any?>): Long {
        fun bytes(key: String) = (snapshot[key] as? Number)?.toLong()
        return AutomaticLimits.Loaded.releasableKv(bytes("kvBufferBytes"), bytes("kvResidentBytes")) + (bytes("computeBufferBytes") ?: 0L).coerceAtLeast(0L)
    }
    internal fun releasableKv(): Long = releasableKv(node.backend.memorySnapshot)
    /** Weights a release frees: the model tensors (the engine's buffer total also counts repacked copies that are not returned); none when streamed. */
    internal fun releasableWeights(snapshot: Map<String, Any?>, streamed: Boolean): Long? {
        val buffers = listOf("modelTensorBytes", "weightsBufferBytes").mapNotNull { (snapshot[it] as? Number)?.toLong()?.takeIf { value -> value > 0 } }
        return if (streamed) 0L else buffers.minOrNull()
    }
    internal fun releasableWeights(): Long? = releasableWeights(node.backend.memorySnapshot, node.backend.loadedStreaming)
    /** [releasableKv] once the cache is in use (written, or a quantized format that is committed at load); 0 before. */
    internal fun initializedKv(): Long = if (node.backend.memorySnapshot["cacheInitialized"] == true || node.backend.loadedKv != KvFormat.F16) releasableKv() else 0L
    /** What releasing the loaded engine returns before a load of [id] (null: a model outside the library, e.g. a search result): the one credit every pre-load estimate uses. */
    internal fun releaseCredit(id: String?): Long = loadedEngine(id ?: "")?.releasedBytes ?: 0L
    /** The resident engine as the planners credit it (its KV, and its weights when [id] replaces it); null when nothing is loaded. */
    internal fun loadedEngine(id: String, active: nodellm.core.LocalModel? = activeRecord()): AutomaticLimits.Loaded? {
        if (node.backend.models.isEmpty()) {
            // A loaded diffusion engine holds no text KV, but releasing it returns its weights like any other engine.
            node.diffusionBackend.loaded ?: return null
            return AutomaticLimits.Loaded(active?.id == id, 0L, false, active?.descriptor?.bytes ?: 0L, false)
        }
        // One snapshot for every share: KV, weights and residency must come from the same capture.
        val snapshot = node.backend.memorySnapshot; val streamed = node.backend.loadedStreaming; val kvFormat = node.backend.loadedKv
        val kv = releasableKv(snapshot)
        val weights = releasableWeights(snapshot, streamed) ?: active?.descriptor?.bytes ?: 0L
        return AutomaticLimits.Loaded(active?.id == id, kv, snapshot["cacheInitialized"] == true || kvFormat != KvFormat.F16, weights, streamed)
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
        node.engine.reconfigure { swap.replace(entry.id, null) { plannedLoad(it) }; node.remembered.remember(entry.fileName); node.remembered.rememberText(entry) }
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
            val textBefore = node.remembered.textFileName()
            swap.replace(id, previous?.id) { plannedLoad(it) }
            if (selection.store(model)) return@reconfigure
            // The new model is resident but its choice was not stored: the previous model is loaded again, and the choice follows it.
            val restored = if (previous == null) { node.backend.close(); node.diffusionBackend.close(); false } else runCatching { swap.replace(previous.id, null) { plannedLoad(it) } }.isSuccess
            val choiceRestored = selection.restore(previous.takeIf { restored }, rememberedBefore, textBefore, model)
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
            node.backend.close(); node.diffusionBackend.close()
        }
    }
    /** The chokepoint for every removal: busy work and the resident-model rules are checked before any file or preference changes. */
    @Synchronized fun remove(id: String, downloadState: String?) {
        nodellm.gateway.ModelRemoval.requireRemovable(id, activeId(), vision.status?.takeIf { it.attached }?.let { projectors.get(it.modelId)?.projectorId }, downloadState, node.operations)
        registry.list().find { it.id == id }?.let { node.remembered.forget(it.fileName) }
        node.backend.prefix.removeFilesOf(registry.file(id)) // before the file goes: its tag is derived from it
        registry.remove(id); node.modelPresets.remove(id); projectors.forget(id)
    }
    private fun currentFile(): File? {
        val name = node.preferences.getString("model-file", null) ?: return null
        require(name.matches(MODEL_FILE)) { "Invalid model path" }
        return File(directory, name)
    }
}
