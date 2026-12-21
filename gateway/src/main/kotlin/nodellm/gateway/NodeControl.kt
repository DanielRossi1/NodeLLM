package nodellm.gateway

/**
 * Platform side of master administration. Only AdminRoutes calls it, and AdminRoutes is
 * reachable only through Gateway.nativeDispatch; HTTP clients never reach these methods.
 */
interface NodeControl {
    val builtinSkills: List<Map<String,String>> get() = emptyList()
    fun skillText(name: String): String = throw IllegalArgumentException("Unknown skill")
    /** Removes the model-created skill [name] of [owner] (null: shared). Packaged skills are never removed. */
    fun forgetModelSkill(owner: String?, name: String): Boolean = false
    val skillLibrary: nodellm.core.SkillLibrary? get() = null
    val modelRepository: ModelRepository? get() = null
    val mcpServers: McpServers? get() = null
    /** Model, engine, network and secret state; secrets are reported only as configured/absent. */
    fun snapshot(): Map<String, Any?>
    fun configureEngine(contextSize: Int, threads: Int)
    /** Client requests decoded together (docs/continuous-batching.md); 1 = one at a time. Saved, then applied by a reload. */
    fun setParallelRequests(value: Int) { throw UnsupportedOperationException("Parallel requests are available only on the phone") }
    /** "cpu" or "gpu" (docs/inference-device.md). GPU is refused with the reason until the on-device self-test passed. */
    fun setInferenceDevice(device: String) { throw UnsupportedOperationException("The inference device is selectable only on the phone") }
    /** "automatic", "always" or "on_demand": when the speech-to-text model stays loaded (docs/speech.md, "Residency"). */
    fun setSpeechResidency(mode: String) { throw UnsupportedOperationException("The speech residency is selectable only on the phone") }
    /** "cpu" or "gpu" for image generation; the GPU path is gated by an on-device agreement self-test at load. */
    fun setDiffusionDevice(device: String) { throw UnsupportedOperationException("The image device is selectable only on the phone") }
    /** Starts the CPU versus GPU check on the loaded model; progress and the verdict arrive through snapshot(). */
    fun runGpuSelfTest() { throw UnsupportedOperationException("The GPU check is available only on the phone") }
    fun setSystemPrompt(prompt: String)
    /** Master-editable general harness that leads every system prompt; blank keeps it impossible here (reset uses the factory text). */
    fun setHarnessPrompt(prompt: String) { throw UnsupportedOperationException("The general harness is editable only on the phone") }
    /** Optional summary compaction of dropped rolling turns; off by default because it costs an extra generation. */
    fun setCompaction(enabled: Boolean) { throw UnsupportedOperationException("Compaction is available only on the phone") }
    /** Starts a GitHub release check now (master consent action from Settings); results arrive through snapshot(). */
    fun checkForUpdate() { throw UnsupportedOperationException("App updates are available only on the phone") }
    /** The master's one consent tap: download, verify and open the system installer for the newest release. */
    fun startAppUpdate() { throw UnsupportedOperationException("App updates are available only on the phone") }
    fun setPort(port: Int)
    /** Write-only provider credential; blank removes it. */
    fun setSearchKey(secret: String)
    fun setHuggingFaceKey(secret: String) { throw UnsupportedOperationException("Hugging Face token is unavailable") }
    fun setModelLimit(bytes: Long) { throw UnsupportedOperationException("Storage configuration is unavailable") }
    /** Opens the platform file picker; progress is reported through snapshot(). */
    /** Stops serving: running work is cancelled in order, the model is released and the app closes. */
    fun stopNode() { throw UnsupportedOperationException("Stopping the node is available only on the phone") }
    /** Opens the system prompt that lets the node keep running without battery restrictions. */
    fun requestBackgroundExemption() { throw UnsupportedOperationException("Battery settings are available only on the phone") }
    /** Measures the thread counts of the loaded model again; the result is returned as the tuning status. */
    fun retuneThreads(): Map<String, Any?> = throw UnsupportedOperationException("Thread tuning is available only on the phone")
    fun pickModel()
    fun reloadModel()
    /** Shows the Android permission prompt of one built-in service bridge; the answer arrives on the phone, not in this call. */
    fun requestServicePermission(service: BuiltinService) { throw NodeBusy("Android permissions are requested only on the phone") }
}

/** Raised by NodeControl when the requested change conflicts with the node state. */
class NodeBusy(message: String) : IllegalStateException(message)
