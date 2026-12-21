package nodellm.android

import nodellm.core.InferenceDevice
import nodellm.core.LocalModel
import nodellm.core.ProjectorMemory
import nodellm.core.VisionVerdictKey
import nodellm.core.VisionVerdictStore

/** What the last load did with the projector of the loaded model; valid only for the engine instance [epoch]. */
internal class VisionStatus(val epoch: Long, val modelId: String, val projectorId: String?, val attached: Boolean, val reason: String?, val extraBytes: Long, val test: VisionSelfTest.Result?, val attach: ProjectorLoadReport?)

/**
 * Vision state of the node. The node offers image input only while the loaded engine has its projector attached, the self-test of
 * that attach passed, and the engine runs the single-sequence CPU path with resident weights (what the image path supports).
 */
internal class VisionNode(private val node: NodeRuntime) {
    @Volatile var status: VisionStatus? = null; private set
    private val backend get() = node.backend

    /** Called once per load, after the model (and parallel lanes) are ready. [reservedOk] is false when the RAM plan left no room for the pair. */
    fun afterLoad(model: LocalModel, pair: ProjectorPair?, reservedOk: Boolean) {
        val epoch = backend.stamp().epoch
        fun set(attached: Boolean, reason: String?, test: VisionSelfTest.Result? = null, report: ProjectorLoadReport? = null) {
            status = VisionStatus(epoch, model.id, pair?.link?.projectorId, attached, reason, if (attached) pair?.extraBytes ?: 0L else 0L, test, report)
            android.util.Log.i("NodeLLM", "vision ${model.displayName}: ${if (attached) "attached" else "text-only ($reason)"}${test?.let { ", self-test ${if (it.passed) "passed" else "failed"} in ${it.ms} ms" } ?: ""}")
        }
        if (pair == null) return set(false, null)
        val file = pair.file
        val refusal = when {
            pair.problem != null -> pair.problem
            file == null -> "The projector file is missing."
            !reservedOk -> "The free RAM could not hold the projector and its encoder (about ${pair.extraBytes shr 20} MiB) with this model, so it loaded text-only."
            backend.loadedStreaming -> "Images are not supported while the weights are streamed from storage."
            backend.loadedDevice == InferenceDevice.GPU -> "Images are not supported with GPU inference; choose the CPU in Administration."
            backend.parallel.enabled -> "Images are not supported while parallel requests are enabled."
            else -> pair.contentProblem()
        }
        if (refusal != null || file == null) return set(false, refusal)
        val report = try { backend.vision.attach(file) } catch (error: Exception) { return set(false, "The projector could not be attached: ${error.message}") }
        if (!report.usable) return set(false, "The projector was refused: ${report.error.ifBlank { "it reports no vision encoder" }}.", report = report)
        val key = verdictKey(model, pair)
        val store = VisionVerdictStore(nodellm.gateway.fileRecordStore(java.io.File(node.context.filesDir, "vision-verdicts")))
        // A stored pass of this exact pair and build replaces the test; any difference, or no key, runs it in full.
        val test = if (key != null && store.passed(key)) VisionSelfTest.cachedPass() else VisionSelfTest.run(backend)
        if (!test.passed) { key?.let(store::forget); backend.vision.detach(); return set(false, "The image self-test failed: ${test.message}", test, report) }
        if (key != null && !test.cached) runCatching { store.recordPass(key) }.onFailure { android.util.Log.w("NodeLLM", "Vision verdict not stored: ${it.message}") }
        set(true, null, test, report)
    }

    /** Identity of the tested pair and build; null when a file is unreadable, which means the test always runs. */
    private fun verdictKey(model: LocalModel, pair: ProjectorPair): VisionVerdictKey? {
        val projector = pair.file ?: return null
        val weights = node.modelStorage.registry.file(model.id)
        if (!weights.isFile || !projector.isFile) return null
        // Every app update reinstalls the native library, so the package update time stands for the runtime build.
        val info = runCatching { node.context.packageManager.getPackageInfo(node.context.packageName, 0) }.getOrNull() ?: return null
        val runtime = listOf(info.versionName, info.lastUpdateTime, CpuBackend.report["variant"]).joinToString("|")
        return VisionVerdictKey(model.sha256, weights.length(), weights.lastModified(), pair.link.projectorSha256, projector.length(), projector.lastModified(), runtime, backend.loadedKv.label)
    }

    /** Null when the loaded model accepts images; otherwise the reason shown to the master. */
    fun unavailable(): String? {
        val current = status
        return when {
            backend.models.isEmpty() -> "No model is loaded."
            current == null || current.epoch != backend.stamp().epoch -> "The loaded model has no vision projector attached."
            !current.attached -> current.reason ?: "The loaded model has no vision projector associated."
            backend.parallel.enabled -> "Images are not supported while parallel requests are enabled."
            !backend.vision.ready -> "The vision projector is no longer attached."
            else -> null
        }
    }

    /** Last attach of the loaded model [id] for the master's page; null when [id] is not the loaded engine's model. */
    fun loadedView(id: String): Map<String, Any?>? {
        val current = status?.takeIf { it.epoch == backend.stamp().epoch && it.modelId == id } ?: return null
        val report = current.attach; val test = current.test
        return mapOf("attached" to current.attached, "reason" to current.reason, "extraBytes" to current.extraBytes, "imageInput" to (unavailable() == null),
            "attachMs" to report?.initMs, "attachRssDeltaBytes" to report?.rssDeltaBytes, "projectorType" to report?.projectorType,
            "selfTest" to test?.let { mapOf("passed" to it.passed, "message" to it.message, "ms" to it.ms, "answer" to it.answer, "imageTokens" to it.imageTokens, "cached" to it.cached) },
            "imageTokenCap" to ProjectorMemory.DEFAULT_IMAGE_TOKENS)
    }
}
