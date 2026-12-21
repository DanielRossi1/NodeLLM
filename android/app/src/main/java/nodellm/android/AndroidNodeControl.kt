package nodellm.android

import nodellm.gateway.NodeBusy
import nodellm.gateway.NodeControl

/** Android implementation of master settings; reached only via AdminRoutes on the native channel. */
class AndroidNodeControl(private val node: NodeRuntime) : NodeControl {
    override val builtinSkills get() = node.builtinSkills.all().map { skill -> mapOf("name" to skill.name,"description" to skill.description,
        "source" to if (skill.name in node.builtinSkills.reserved()) "packaged" else "model",
        "owner" to nodellm.gateway.ModelSkills.ownerToken(skill.owner)) }
    override fun skillText(name: String) = node.builtinSkills.body(name)
    override val mcpServers get() = node.mcp
    override fun forgetModelSkill(owner: String?, name: String) = node.modelSkills.remove(name, owner)
    override val skillLibrary get() = node.skills
    override val modelRepository by lazy { AndroidModelRepository(node) }
    private val models = ModelImport(node)

    /** Each field degrades alone: a failing reader becomes null and is named in "readErrors" instead of failing the page. */
    override fun snapshot(): Map<String, Any?> {
        val failures = mutableListOf<String>()
        fun <T> field(name: String, block: () -> T): T? = nodellm.core.SnapshotFields.read(failures, name, null, block)
        val active = field("activeModel") { node.modelStorage.activeId() }
        val preset = field("preset") { active?.let { node.modelStorage.preset(it) } }
        val threads = field("threadsEffective") { active?.let { id -> preset?.let { node.modelStorage.threadsOf(id, it) } } }
        return linkedMapOf(
            "model" to field("model") { node.backend.models.firstOrNull()?.id },
            "runtimeReady" to field("runtimeReady") { node.backend.models.isNotEmpty() },
            "toolTemplate" to field("toolTemplate") { node.backend.models.firstOrNull()?.tools == true },
            "batteryUnrestricted" to field("batteryUnrestricted") { node.context.getSystemService(android.os.PowerManager::class.java).isIgnoringBatteryOptimizations(node.context.packageName) },
            "activity" to field("activity") { node.operations.snapshot() },
            "modelTask" to field("modelTask") { node.modelTask.view() },
            "pickerAvailable" to (node.modelPicker != null),
            "contextSize" to field("contextSize") { preset?.contextSize ?: node.contextSize },
            "threads" to field("threads") { threads?.decode ?: node.threads },
            "threadsBatch" to field("threadsBatch") { threads?.batch ?: node.threads },
            "threadsAutomatic" to field("threadsAutomatic") { preset?.automaticThreads ?: !node.preferences.contains("threads") },
            "cpuTopology" to field("cpuTopology") { nodellm.core.CpuTopologyView.describe(node.cpuTopology) },
            "threadTuning" to field("threadTuning") { node.tuning.status(active) },
            "logicalCpus" to Runtime.getRuntime().availableProcessors(),
            "systemPrompt" to field("systemPrompt") { node.backend.systemPrompt }, "port" to node.serverPort,
            "harnessPrompt" to field("harnessPrompt") { node.backend.harnessPrompt }, "harnessDefault" to nodellm.core.NodeInstructions.HARNESS,
            "compactionEnabled" to field("compactionEnabled") { node.backend.compactionEnabled },
            "appVersion" to field("appVersion") { updates.currentVersion() }, "updateAvailableVersion" to field("updateAvailableVersion") { updates.availableVersion() },
            "updateState" to field("updateState") { updates.state() }, "updateProgress" to field("updateProgress") { updates.progress() }, "updateError" to field("updateError") { updates.error() },
            "listeningPort" to field("listeningPort") { node.server?.listeningPort }, "urls" to field("urls") { node.urls() }, "status" to node.status,
            "fingerprint" to field("fingerprint") { node.server?.certificateFingerprint },
            "searchConfigured" to field("searchConfigured") { node.searchSecret.configured() }, "huggingFaceConfigured" to field("huggingFaceConfigured") { node.huggingFaceSecret.configured() },
            "maximumModelBytes" to field("maximumModelBytes") { node.maximumModelBytes() },
            "parallelRequests" to field("parallelRequests") { ParallelRequestsSetting.read(node.preferences) },
            "parallelLanes" to field("parallelLanes") { node.backend.parallel.clients }, "parallelReason" to field("parallelReason") { node.backend.parallel.reason },
            "speechModel" to field("speechModel") { node.modelStorage.speechStatus() },
            "inferenceDevice" to field("inferenceDevice") { GpuDeviceView.snapshot(node, node.gpu.running || node.modelTask.state == "LOADING") },
            "diffusionDevice" to field("diffusionDevice") { NodePreferences.diffusionDevice(node.preferences) },
            "readErrors" to failures)
    }

    override fun configureEngine(contextSize: Int, threads: Int) {
        node.operations.requireIdle()
        node.modelStorage.activeId()?.let { id -> val preset = node.modelStorage.preset(id); node.modelStorage.savePreset(id,preset.copy(contextSize=contextSize,threads=threads,automatic=false,automaticThreads=false,generation=preset.generation.copy(maximumTokens=minOf(preset.generation.maximumTokens,contextSize-1)))); return }
        check(node.preferences.edit().putInt("context-size", contextSize).putInt("threads", threads).commit()) { "Could not save." }
    }

    /** Saved for every load; a loaded model is reloaded so the lanes (and their KV) change now. */
    override fun setSpeechResidency(mode: String) {
        node.operations.requireIdle()
        ResidencyModeSetting.save(node.preferences, nodellm.gateway.SpeechResidencyMode.parse(mode) ?: throw IllegalArgumentException("Unknown mode"))
    }

    override fun setParallelRequests(value: Int) {
        node.operations.requireIdle()
        ParallelRequestsSetting.save(node.preferences, value)
        if (node.backend.models.isNotEmpty() && node.backend.parallel.clients != value) models.reload()
    }

    /** Saved after the gate (probe, self-test for this model and driver, F16 and resident); a loaded model reloads on the new device. */
    override fun setInferenceDevice(device: String) {
        node.operations.requireIdle()
        val chosen = nodellm.core.InferenceDevice.parse(device) ?: throw IllegalArgumentException("Unknown inference device")
        node.gpu.select(chosen)
        if (node.backend.models.isNotEmpty() && node.gpu.active != chosen) models.reload()
    }

    /** Saved for the next image-model load; a loaded image model reloads on the new device (self-test gated). */
    override fun setDiffusionDevice(device: String) {
        node.operations.requireIdle()
        require(device in setOf("cpu", "gpu")) { "Unknown diffusion device" }
        check(NodePreferences.saveDiffusionDevice(node.preferences, device)) { "Could not save." }
        if (node.imageEngine.loaded != null) models.reload()
    }

    override fun runGpuSelfTest() {
        node.operations.requireIdle()
        models.run("LOADING", "Checking the GPU against the CPU…", "GPU check finished.") { node.modelStorage.loadNotice = node.gpu.selfTest() }
    }

    override fun retuneThreads(): Map<String, Any?> = node.tuning.retune(node.modelStorage.activeId() ?: throw NodeBusy("Load a model before tuning its threads."))

    override fun setSystemPrompt(prompt: String) {
        node.operations.requireIdle()
        node.modelStorage.activeId()?.let { id -> node.modelStorage.savePreset(id,node.modelStorage.preset(id).copy(systemPrompt=prompt)); return }
        try { node.engine.reconfigure { node.backend.systemPrompt = prompt } }
        catch (_: IllegalStateException) { throw NodeBusy("Wait for running requests to finish before changing the system prompt.") }
        check(node.preferences.edit().putString("system-prompt", prompt).commit()) { "Could not save." }
    }

    /** Saved preference first; the live backend picks it up for the next generation (the system is re-encoded every turn). */
    override fun setHarnessPrompt(prompt: String) {
        node.operations.requireIdle()
        check(node.preferences.edit().putString("harness-prompt", prompt).commit()) { "Could not save." }
        node.backend.harnessPrompt = prompt
    }

    override fun setCompaction(enabled: Boolean) {
        check(node.preferences.edit().putBoolean("compaction-enabled", enabled).commit()) { "Could not save." }
        node.backend.compactionEnabled = enabled
    }

    override fun setPort(port: Int) {
        check(node.preferences.edit().putInt("port", port).putBoolean("port-custom", true).commit()) { "Could not save." }
    }

    override fun setSearchKey(secret: String) = node.searchSecret.save(secret)
    override fun setHuggingFaceKey(secret: String) = node.huggingFaceSecret.save(secret)
    override fun setModelLimit(bytes: Long) {
        require(bytes in nodellm.core.ModelSizeLimit.MINIMUM_BYTES..nodellm.core.ModelSizeLimit.MAXIMUM_BYTES)
        check(node.preferences.edit().putLong("maximum-model-bytes", bytes).commit())
    }

    override fun pickModel() {
        val picker = node.modelPicker ?: throw NodeBusy("Open NodeLLM on the phone to choose a model file.")
        node.operations.requireIdle()
        picker()
    }

    override fun requestServicePermission(service: nodellm.gateway.BuiltinService) {
        val prompt = node.servicePermissionPrompt ?: throw NodeBusy("Open NodeLLM on the phone to allow ${service.label}.")
        prompt(service)
    }

    override fun reloadModel() {
        node.operations.requireIdle()
        models.reload()
    }

    val updates: AppUpdateManager by lazy { AppUpdateManager(node) }
    init { updates.maybeCheckAtStartup() }
    override fun checkForUpdate() = updates.checkAsync()
    override fun startAppUpdate() = updates.startAsync()

    fun importModel(uri: android.net.Uri) = models.import(uri)
    override fun stopNode() = NodeShutdown.request(node.context)
    @android.annotation.SuppressLint("BatteryLife") // a server node: the master asks for it explicitly, with the cost explained
    override fun requestBackgroundExemption() {
        node.context.startActivity(android.content.Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            android.net.Uri.parse("package:${node.context.packageName}")).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
