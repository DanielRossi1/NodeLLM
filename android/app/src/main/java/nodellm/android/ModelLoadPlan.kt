package nodellm.android

import nodellm.core.AutomaticLimits
import nodellm.core.ContextChoice
import nodellm.core.InferenceDevice
import nodellm.core.KvFormatFilter
import nodellm.core.LoadPlanner

/**
 * Plans a load of [id]. The pre-release plan refuses an impossible target before the resident engine is released;
 * the returned load plans again with the RAM measured after the release, and its refusal restores the previous model.
 * A model with an associated projector is planned with the projector and encoder charged as resident weights
 * ([ProjectorPair.withPair]); when that plan does not fit resident, the model is planned and loaded text-only and the reason is kept.
 */
internal fun ModelStorage.plannedLoad(id: String): () -> Unit {
    val model = registry.get(id); val preset = preset(id); val described = model.descriptor.forPreset(preset)
    if (model.descriptor.isImageModel) {
        val family = model.descriptor.imageFamily!!
        val (minW, minH) = nodellm.gateway.ImageMemory.minimumSize(family)
        val estimate = nodellm.gateway.ImageMemory.estimate(model.descriptor.bytes, family, minW, minH)
        require(estimate <= availableRam() + releaseCredit(id)) {
            "Not enough free RAM for this image model at ${minW}x${minH} (needs about ${estimate / (1024 * 1024)} MiB, ${availableRam() / (1024 * 1024)} MiB free). Unload the current model or choose a smaller quantization."
        }
        val threads = threadsOf(id, preset)
        return { loadNotice = null
            check(node.loadMarker.begin(model.fileName, System.currentTimeMillis())) { "Could not record the model load; nothing was loaded." }
            try {
                node.diffusionBackend.load(registry.file(id), model.id, model.displayName, family, threads.decode)
                node.loadMarker.clearInterruptions()
            } finally { node.loadMarker.end() }
        }
    }
    require((model.descriptor.contextLength ?: Long.MAX_VALUE) >= 128) { "This model declares a context length below 128 tokens and cannot be loaded." }
    // A saved KV format the model no longer supports falls back for this load only; the saved value stays.
    val format = KvFormatFilter.effective(preset.kvFormat, model.descriptor, preset.contextSize, availableRam() + releaseCredit(id), totalRam())
    format.reason?.let { android.util.Log.w("NodeLLM", "$it; loading ${format.format.label} for this load only") }
    val pair = ProjectorPair.forModel(model, projectors, registry)
    val withPair = ProjectorPair.withPair(described, pair)
    fun plan(descriptor: nodellm.core.ModelDescriptor, loaded: AutomaticLimits.Loaded?) = ContextChoice.withReservedOutput(LoadPlanner.plan(descriptor, format.format, availableRam(), totalRam(), loaded,
        preset.automatic, preset.contextSize, preset.streaming), node.fixedPrompt(preset, id, count = false).tokens)
    val before = runCatching { plan(withPair ?: described, loadedEngine(id)) }.getOrElse { if (withPair == null) throw it else plan(described, loadedEngine(id)) }
    android.util.Log.i("NodeLLM", "load ${model.displayName}: planned ${before.context} tokens, streamed=${before.streamed} before release, ${availableRam() shr 20} MiB free plus ${(releaseCredit(id)) shr 20} MiB credited")
    val threads = threadsOf(id, preset)
    return { loadNotice = null
        val textOnly = plan(described, null)
        // The projector is reserved when the window is chosen: the largest resident window with the pair, never the streamed plan that would drop it.
        val joint = withPair?.takeIf { !preset.streaming }?.let { runCatching { LoadPlanner.residentPlan(it, format.format, availableRam(), totalRam(), null, preset.automatic, preset.contextSize)
            ?.let { found -> ContextChoice.withReservedOutput(found, node.fixedPrompt(preset, id, count = false).tokens) } }.getOrNull() }
        val now = joint ?: textOnly
        val batch = preset.batchFor(now.streamed) // the planner may stream a preset saved as resident
        android.util.Log.i("NodeLLM", "load ${model.displayName}: ${now.context} tokens, streamed=${now.streamed}, batch=${batch.batch}/${batch.microBatch}, ${availableRam() shr 20} MiB free after release, projector=${pair != null && joint != null}")
        check(node.loadMarker.begin(model.fileName, System.currentTimeMillis())) { "Could not record the model load; nothing was loaded." }
        try {
            val decision = node.gpu.load(model.sha256, node.gpu.limit(preset, format.format, now.streamed)) { device -> node.backend.load(registry.file(id),model.displayName,now.context,threads.decode,
                now.maximumTokens?.let { preset.generation.copy(maximumTokens=it) } ?: preset.generation,preset.systemPrompt,format.format.key,now.streamed,threads.batch,batch,preset.weightsInRam,device,valueCache=format.format.value) }
            node.backend.enableParallel(if (decision.device == InferenceDevice.GPU) 1 else ParallelRequestsSetting.read(node.preferences), availableRam()) // docs/continuous-batching.md
            node.loadMarker.clearInterruptions() // a finished load ends the run of interruptions; a failed write keeps the guard stricter
        } finally { node.loadMarker.end() }
        vision.afterLoad(model, pair, joint != null)
        val reduced = joint?.takeIf { it.context < textOnly.context }?.let { "Vision projector attached: context ${it.context} tokens instead of ${textOnly.context}." }
        loadNotice = listOfNotNull(now.notice, reduced, vision.status?.reason?.takeIf { pair != null }).joinToString(" ").ifEmpty { null }
        // The warm-up is marked first: a thread sweep started for this load waits for it (TuningGate "warm-up").
        node.prefixWarmup.afterLoad()
        if (preset.automaticThreads && node.backend.loadedDevice == InferenceDevice.CPU) node.tuning.afterLoad(id) // thread sweeps time the CPU
    }
}
