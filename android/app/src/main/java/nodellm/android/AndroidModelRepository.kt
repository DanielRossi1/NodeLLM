package nodellm.android

import nodellm.gateway.ModelRepository
import nodellm.core.KvFormatRules
import nodellm.gateway.NodeBusy
import nodellm.gateway.ActiveSpeechModel

class AndroidModelRepository(private val node: NodeRuntime) : ModelRepository {
    private val http = HubHttp { node.huggingFaceSecret.read() }
    private val hub = HubCatalog(http)
    private val importer = ModelImport(node)
    private val downloads = ModelDownload({ node.modelStorage.registry }, http, node::notifyUi, { node.maximumModelBytes() },
        DownloadRetry(), { NetworkStatus.online(node.context) }, { node.server != null }, { !node.engine.idle() }, BackgroundThreads::lower) { projector, modelId -> projectors.associate(projector, modelId) }
    private val projectors = ProjectorAdmin(node, hub)
    /** A validated network resumes a download that network loss paused; a user pause is never resumed here. Not registered until [startNetworkWatch]. */
    private val networkWatch = DownloadNetworkWatch(node.context) {
        Thread({ runCatching { downloads.networkRestored(node.server != null) } }, "nodellm-download-resume").apply { isDaemon = true; start() }
    }
    /** Registers the network callback. Called once, as the last step of NodeRuntime construction, so no callback sees a half-built node. */
    fun startNetworkWatch() = networkWatch.start()
    /** The active speech model for the speech chain and this listing (see [ActiveSpeechModel]). */
    fun activeSpeech(): ActiveSpeechModel = node.modelStorage.activeSpeech()
    /** Free RAM for main-model verdicts: the selected speech model stays resident beside the chat model. */
    private fun availableRam(): Long = node.modelStorage.planningRam()
    /** Device free RAM as measured now, for speech-model verdicts (a speech model is judged against the RAM it would meet, not itself). */
    private fun freeRam(): Long = node.modelStorage.availableRam()
    private fun totalRam(): Long = node.modelStorage.totalRam()
    /** The model whose instance is really loaded: a selected file alone holds no memory. [selected] is the selected record. */
    private fun loadedActive(id: String, selected: nodellm.core.LocalModel? = node.modelStorage.activeRecord()): Boolean = node.backend.models.isNotEmpty() && selected?.id == id
    /** Weights the engine reports for the loaded instance; the llama model size stays known when no context buffers exist. */
    private fun observedWeights(id:String, selected: nodellm.core.LocalModel? = node.modelStorage.activeRecord()):Long? = if(loadedActive(id, selected)) node.modelStorage.releasableWeights()?.takeIf { it > 0 } else null
    /** Verdict for [id]. The loaded model is judged as if reloaded: its held weights and KV buffers are credited back to free RAM.
     *  [selected] is read once by the caller, so a listing does not re-read the library for every model. */
    private fun memoryAssessment(id: String,descriptor: nodellm.core.ModelDescriptor,context: Int,cache: nodellm.core.KvFormat,free: Long,streaming: Boolean = false,
                                 selected: nodellm.core.LocalModel? = node.modelStorage.activeRecord(),
                                 speech: Long? = node.modelStorage.speechPlanningReserve(),
                                 preset: nodellm.core.ModelPreset = preset(id), records: List<nodellm.core.LocalModel>? = null): Map<String,Any?> {
        val context = context.coerceIn(128, nodellm.core.RuntimeLimits.MAX_CONTEXT)
        val active=loadedActive(id, selected)
        val resident=if(active) node.modelStorage.initializedKv() else 0L
        val held=if(active) nodellm.core.ModelMemory.heldByLoadedInstance(descriptor,observedWeights(id, selected),node.backend.loadedStreaming,resident) else 0L
        val loaded=active && node.backend.models.firstOrNull()?.contextSize==context && node.backend.loadedKv==cache
        // Another model: the loaded one is unloaded before this load (ModelSwap), so its weights and KV count as released.
        val released=if(active) 0L else node.modelStorage.loadedEngine(id, selected)?.releasedBytes ?: 0L
        val memory=nodellm.core.ModelMemory.estimate(descriptor.forPreset(preset),context,free,true,cache,observedWeights(id, selected),streamed=streaming,credit=if(active) held else released,
            totalBytes=totalRam(), note=if(released>0) nodellm.core.ModelMemory.SWITCH_NOTE else null)
        val view=nodellm.core.ModelFit.assess(memory,loaded)
        val full = if (released <= 0) view else view+mapOf("switchFrom" to selected?.displayName,"switchReleasedBytes" to released)
        return full + (if (records == null) projectors.memory(id, full) else projectors.memory(id, full, records)) + ("speechResidentBytes" to speech)
    }
    override fun memory(id: String,context: Int,cache: nodellm.core.KvFormat, streaming: Boolean): Any {
        val descriptor=nodellm.gateway.ChatModelFile.checked(nodellm.core.ModelDescriptor.describe(node.modelStorage.registry.file(id)))
        require(descriptor.contextLength==null || context<=descriptor.contextLength) { "Context exceeds the limit declared by the model" }
        KvFormatRules.unsupportedReason(descriptor, cache)?.let { throw IllegalArgumentException("Unsupported KV cache format for this model: $it") }
        val limits = node.modelStorage.automaticLimits(id,cache,streaming,node.fixedPrompt(preset(id),id,count=false).tokens)
        return memoryAssessment(id,descriptor,context,cache,availableRam(),streaming) +
            ("automatic" to mapOf("contextSize" to limits.contextSize,"maximumTokens" to limits.maximumTokens,"kvBytes" to limits.kvBytes,
                "freeBytes" to limits.freeBytes,"ramLimited" to limits.ramLimited,"streamed" to limits.streamed,
                "memory" to memoryAssessment(id,descriptor,limits.contextSize,cache,availableRam(),limits.streamed)))
    }
    /** Every KV format with its compatibility, RAM fit at [context] and the recommendation (master only). */
    override fun kvFormats(id: String, context: Int): Any {
        val descriptor = nodellm.gateway.ChatModelFile.checked(nodellm.core.ModelDescriptor.describe(node.modelStorage.registry.file(id)))
        require(descriptor.contextLength == null || context <= descriptor.contextLength) { "Context exceeds the limit declared by the model" }
        val availableNow = node.modelStorage.availableRam(); val totalNow = totalRam()
        val rows = nodellm.core.KvFormatFilter.evaluate(descriptor, context, node.modelStorage.planningRam(availableNow) + node.modelStorage.releaseCredit(id), totalNow, observedWeights(id))
        val stored = preset(id).kvCache
        return mapOf("context" to context, "stored" to stored.name, "storedSupported" to rows.any { it.format == stored && it.supported },
            "recommended" to rows.firstOrNull { it.recommended }?.format?.name, "ramAvailableBytes" to availableNow,
            "totalRamBytes" to totalNow, "formats" to rows.map { it.view() })
    }
    override fun estimate(repository: String, revision: String, path: String, context: Int): Any {
        val variant = hub.resolve(repository,revision,path)
        val descriptor = HubModelHeader(http).inspect(variant)
        if (descriptor.isSpeechModel) return mapOf("kind" to variant.kind, "descriptor" to descriptor, "notLoadable" to descriptor.notLoadable,
            "memory" to SpeechModelMemory.assessment(descriptor, freeRam()))
        val released=node.modelStorage.releaseCredit(null)   // the loaded engine is unloaded before a downloaded model loads
        val speech = node.modelStorage.speechPlanningReserve()
        return projectors.companion(descriptor, availableRam()) + mapOf("descriptor" to descriptor,"notLoadable" to descriptor.notLoadable,"memory" to nodellm.core.ModelFit.assess(nodellm.core.ModelMemory.estimate(descriptor,context,availableRam(),false,totalBytes=totalRam(),credit=released,
            note=if(released>0) nodellm.core.ModelMemory.SWITCH_NOTE else null)) + ("speechResidentBytes" to speech))
    }
    override fun preset(id: String) = node.modelStorage.preset(id)
    override fun performanceCores(): Int = nodellm.core.ThreadPlanning.performanceCores(node.cpuTopology)
    override fun savePreset(id: String, preset: nodellm.core.ModelPreset) {
        if (node.modelStorage.activeId() == id) node.operations.requireIdle()
        // Fresh header read: older registry records lack the sliding-window fields used by the estimate.
        val descriptor = nodellm.gateway.ChatModelFile.checked(nodellm.core.ModelDescriptor.describe(node.modelStorage.registry.file(id)))
        KvFormatRules.unsupportedReason(descriptor, preset.kvFormat)?.let { throw IllegalArgumentException("Unsupported KV cache format for this model: $it") }
        val loaded=node.modelStorage.activeId()==id && node.backend.models.firstOrNull()?.contextSize==preset.contextSize && node.backend.loadedKv==preset.kvFormat
        val estimate=nodellm.core.ModelMemory.estimate(descriptor.forPreset(preset),preset.contextSize,availableRam(),true,preset.kvFormat,observedWeights(id),streamed=preset.streaming,credit=node.modelStorage.releaseCredit(id),totalBytes=totalRam())
        require(preset.automatic || nodellm.core.ModelFit.canConfigure(estimate,loaded)) {
            "This context exceeds the current free-RAM estimate. Use Automatic, choose a smaller context, or unload the current model before configuring its replacement." }
        try { node.modelStorage.savePreset(id,preset) } catch (error: IllegalStateException) { if (!node.engine.idle()) throw NodeBusy("Wait for requests to finish before changing the preset") else throw error }
    }
    /**
     * The library row verdict of [model], from the records and RAM readings the listing already holds (nothing is read per model but its own preset).
     * The loaded model is judged at its resident window; an Automatic model that is not loaded at the window and streaming its load would choose
     * now ([automaticLimits], the planner behind Load), never at a fixed seed; a manual preset at its own numbers.
     */
    private fun rowAssessment(model: nodellm.core.LocalModel, records: List<nodellm.core.LocalModel>, selected: nodellm.core.LocalModel?, speech: Long?, planned: Long,
                              available: Long, total: Long): Map<String, Any?> {
        if (model.descriptor.isSpeechModel) return SpeechModelMemory.assessment(model.descriptor, available)
        if (model.descriptor.isImageModel) return ImageModelMemory.assessment(model.descriptor, available + node.modelStorage.releaseCredit(model.id))
        val preset = node.modelStorage.preset(model)
        val residentContext = if (selected?.id == model.id) node.backend.models.firstOrNull()?.contextSize else null
        val limits = if (residentContext == null && preset.automatic && model.descriptor.notLoadable == null) runCatching {
            val format = nodellm.core.KvFormatFilter.effective(preset.kvFormat, model.descriptor, preset.contextSize, planned + node.modelStorage.releaseCredit(model.id), total).format
            format to automaticLimits(model.descriptor, format, preset.streaming, node.fixedPrompt(preset, model.id, count = false).tokens, planned, total, node.modelStorage.loadedEngine(model.id, selected))
        }.getOrNull() else null
        val context = residentContext ?: limits?.second?.contextSize ?: preset.contextSize
        return memoryAssessment(model.id, model.descriptor, context, limits?.first ?: preset.kvFormat, planned, limits?.second?.streamed ?: preset.streaming, selected, speech, preset, records)
    }
    override fun library(): Map<String, Any?> {
        val availableNow = node.modelStorage.availableRam()
        val records=node.modelStorage.registry.list()
        // Read once for the whole listing: every model's assessment compares against the same selected record and speech estimate.
        val selected=node.modelStorage.activeRecord()
        val speech=node.modelStorage.speechPlanningReserve()
        val planned=node.modelStorage.planningRam(availableNow, speech)
        val total = totalRam()
        return mapOf("models" to records, "memory" to records.associate { model -> model.id to rowAssessment(model, records, selected, speech, planned, availableNow, total) }, "active" to selected?.id.takeIf { node.backend.models.isNotEmpty() },
            "speech" to node.modelStorage.speechStatus(), "tts" to node.voiceModels.library(),
            "loadNotice" to node.modelStorage.loadNotice, "vision" to projectors.view(records), "lastChosen" to node.remembered.lastText(records)?.id,
            "task" to node.modelTask.view(), "notLoadable" to records.mapNotNull { m -> m.descriptor.notLoadable?.let { m.id to it } }.toMap(), "download" to downloads.view(), "ramAvailableBytes" to availableNow,
            "storageFreeBytes" to node.modelStorage.registry.directory.usableSpace,
            "orphans" to node.modelStorage.registry.unregistered().let { files -> mapOf("files" to files.map { mapOf("name" to it.name, "bytes" to it.length()) }, "bytes" to files.sumOf { it.length() }) },
            "defaultContextSize" to node.contextSize, "logicalCpus" to Runtime.getRuntime().availableProcessors(),
            "maximumModelBytes" to node.maximumModelBytes(),
            "engineMemory" to node.backend.memorySnapshot,"weightLoad" to node.backend.prefetchStats(),"appPssBytes" to android.os.Debug.getPss()*1024L)
    }
    override fun search(query: String) = hub.search(query)
    override fun variants(repository: String) = hub.variants(repository)
    override fun download(repository: String, revision: String, path: String): Any {
        check(node.server != null) { "Start the node service first" }
        return downloads.start(hub.resolve(repository, revision, path))
    }
    /** Light state for the 2-second loops (locks, notifications): no library or RAM assessment work. */
    fun downloadView(): Map<String, Any?> = downloads.view().let { mapOf("state" to it.state, "variant" to it.variant?.let { v -> mapOf("path" to v.path) }, "error" to it.error, "failedAttempts" to it.failedAttempts, "notice" to it.notice) }
    override fun downloadProjector(id: String, repository: String, revision: String, path: String): Any {
        check(node.server != null) { "Start the node service first" }; node.modelStorage.registry.get(id)
        return downloads.start(hub.resolve(repository, revision, path), id) }
    override fun linkProjector(id: String, projectorId: String) = projectors.link(id, projectorId)
    override fun unlinkProjector(id: String) = projectors.unlink(id)
    override fun projectorOffers(id: String): Any = projectors.offers(id)
    override fun pauseDownload() = downloads.pause()
    override fun resumeDownload(): Any { check(node.server != null) { "Start the node service first" }; return downloads.resume() }
    override fun cancelDownload() = downloads.cancel()
    override fun load(id: String) {
        node.operations.requireIdle()
        val record = node.modelStorage.registry.list().find { it.id == id } ?: throw IllegalArgumentException("Model not in the library")
        record.descriptor.notLoadable?.let { throw IllegalArgumentException(it) }
        importer.load(id, record.displayName) { "Could not load ${record.displayName}: this runtime does not support its architecture " +
            "(${record.descriptor.architecture ?: "unknown"}) or quantization (${record.descriptor.quantization}), or the file is damaged." }
    }
    override fun contextChoice(id: String): Any {
        val model = node.modelStorage.registry.get(id); val preset = preset(id); val fixed = node.fixedPrompt(preset, id); val isLoaded = node.modelStorage.activeRecord()?.id == id
        val format = nodellm.core.KvFormatFilter.effective(preset.kvFormat, model.descriptor, preset.contextSize, availableRam() + node.modelStorage.releaseCredit(id), totalRam()).format
        fun table(descriptor: nodellm.core.ModelDescriptor) = nodellm.core.ContextChoice.table(descriptor, format, availableRam(), totalRam(), node.modelStorage.loadedEngine(id),
            fixed.tokens, preset.contextSize.takeUnless { preset.automatic }, preset.streaming)
        val choice = table(model.descriptor.forPreset(preset))
        return mapOf("vision" to projectors.slider(model, ::table), "minimum" to choice.minimum, "maximum" to choice.maximum, "default" to choice.default, "minimumReason" to choice.minimumReason,
            "maximumReason" to choice.maximumReason, "fixedPromptTokens" to choice.fixedPromptTokens, "fixedPromptEstimated" to !fixed.exact, "loaded" to isLoaded, "loadedContext" to (if (isLoaded) node.backend.models.firstOrNull()?.contextSize else null), "canLoad" to choice.canLoad,
            "kvFormat" to format.label, "savedManual" to !preset.automatic, "availableBytes" to availableRam(), "rows" to choice.rows)
    }
    override fun loadWithContext(id: String, contextSize: Int) { chooseContext(id, contextSize); load(id) }
    /** Validates the window against the model's range and saves it as the manual context; the loader then places the weights for it. */
    internal fun chooseContext(id: String, contextSize: Int) {
        node.operations.requireIdle()
        val model = node.modelStorage.registry.get(id); val preset = preset(id)
        val fixed = node.fixedPrompt(preset, id).tokens
        val limits = nodellm.core.ContextChoice.minimum(model.descriptor, fixed)..nodellm.core.ContextChoice.maximum(model.descriptor)
        require(contextSize in limits) { "Context must be between ${limits.first} and ${limits.last} tokens for this model" }
        val output = nodellm.core.ContextChoice.outputFor(contextSize, fixed)
        node.modelStorage.savePreset(id, preset.copy(automatic = false, contextSize = contextSize, generation = preset.generation.copy(maximumTokens = output)))
    }
    override fun unload() { node.modelStorage.unload(); node.notifyUi() }
    override fun selectSpeech(id: String?) {
        if (id != null) require(node.modelStorage.registry.get(id).descriptor.isSpeechModel) { "Only a speech-to-text model can be the speech model" }
        node.modelStorage.speechSelection().select(id); node.notifyUi()
    }
    override fun ttsLibrary(): Map<String, Any?> = node.voiceModels.library()
    override fun downloadTts(packageId: String): Any {
        check(node.server != null) { "Start the node service first" }
        check(downloads.view().state !in setOf("DOWNLOADING", "VERIFYING", "PAUSED", "FAILED")) { "Finish or cancel the model download first" }
        return node.voiceModels.download.start(packageId)
    }
    override fun pauseTtsDownload(): Any = node.voiceModels.download.pause()
    override fun resumeTtsDownload(): Any { check(node.server != null) { "Start the node service first" }; return node.voiceModels.download.resume() }
    override fun cancelTtsDownload(): Any = node.voiceModels.download.cancel()
    override fun selectTts(id: String?, voice: Int?, speed: Float?, quality: String?) { node.voiceModels.select(id, voice, speed, quality); node.notifyUi() }
    override fun removeTts(id: String) { node.voiceModels.remove(id); node.notifyUi() }
    /** Only while no model task runs and no download can be writing or registering a file. */
    override fun removeOrphans(names: Set<String>): Any {
        node.operations.requireIdle(); check(downloads.view().state !in setOf("DOWNLOADING", "VERIFYING", "PAUSING", "CANCELLING")) { "Wait for the download to finish or pause it first" }
        return node.modelStorage.registry.removeUnregistered(names).also { node.notifyUi() }
    }
    override fun remove(id: String) { node.modelStorage.remove(id, downloads.view().state); node.notifyUi() }
}
