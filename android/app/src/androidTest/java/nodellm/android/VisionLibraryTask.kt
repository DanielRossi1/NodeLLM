package nodellm.android

import android.app.Instrumentation
import com.google.gson.JsonParser

/**
 * Test task "visionlibrary": adds one vision pair to the master's library through the app's own Hugging Face path (HubCatalog,
 * HubHttp, ModelDownload with the companion association), loads it through the repository like the Models page, reads the capability
 * and the Vision view the master sees, then loads the previously active model again. Existing models, presets and keys are never
 * touched; a file already in the library (same SHA-256) is reused, not downloaded again.
 * Arguments: repository, textFile, projectorFile, revision (40 hex), restore (optional library id; default the model active at the start).
 */
object VisionLibraryTask {
    fun run(instrumentation: Instrumentation, arguments: android.os.Bundle): Map<String, Any?> {
        val node = (instrumentation.targetContext.applicationContext as NodeApplication).node
        val repository = node.control.modelRepository as AndroidModelRepository
        val registry = node.modelStorage.registry; val http = HubHttp(); val catalog = HubCatalog(http)
        val repo = arguments.getString("repository") ?: error("Missing repository"); val revision = arguments.getString("revision") ?: error("Missing revision")
        val text = catalog.resolve(repo, revision, arguments.getString("textFile") ?: error("Missing textFile"))
        val projector = catalog.resolve(repo, revision, arguments.getString("projectorFile") ?: error("Missing projectorFile"))
        val previous = arguments.getString("restore") ?: node.modelStorage.activeId()
        val report = linkedMapOf<String, Any?>("previousActive" to previous, "libraryBefore" to registry.list().map { it.displayName }, "memoryStart" to BenchEnv.memory())
        val admin = ProjectorAdmin(node, catalog)
        val downloads = ModelDownload({ registry }, http, {}, { 8L shl 30 }, onCompanion = { file, model -> admin.associate(file, model) })
        fun fetch(variant: HubVariant, companionFor: String?): Map<String, Any?> {
            registry.list().find { it.sha256 == variant.sha256 }?.let { return mapOf("reused" to true, "id" to it.id) }
            val start = System.nanoTime(); downloads.start(variant, companionFor)
            var state = downloads.view()
            while (state.state != "COMPLETED") {
                check(state.state != "FAILED") { "Download failed: ${state.error}" }
                check((System.nanoTime() - start) < 3_600_000_000_000L) { "Download timed out in ${state.state}" }
                Thread.sleep(2_000); state = downloads.view()
            }
            val seconds = (System.nanoTime() - start) / 1e9
            return mapOf("reused" to false, "seconds" to seconds, "megabytesPerSecond" to variant.bytes / 1e6 / seconds, "notice" to state.notice)
        }
        val textId: String
        report["textDownload"] = fetch(text, null)
        textId = registry.list().first { it.sha256 == text.sha256 }.id
        report["projectorDownload"] = fetch(projector, textId)
        val projectorRecord = registry.list().first { it.sha256 == projector.sha256 }
        if (node.modelStorage.projectors.get(textId)?.projectorId != projectorRecord.id) report["explicitLink"] = admin.associate(projectorRecord, textId)
        val link = node.modelStorage.projectors.get(textId) ?: error("The projector is not associated")
        report["link"] = mapOf("projectorId" to link.projectorId, "sha256" to link.projectorSha256, "bytes" to link.projectorBytes, "repository" to link.repository,
            "revision" to link.revision, "path" to link.remotePath, "projectionDim" to link.projectionDim, "source" to link.source)
        check(link.projectorSha256 == projector.sha256 && link.revision == revision) { "Stored SHA or provenance differs from the Hub's" }
        report["viewBeforeLoad"] = JsonParser.parseString(gson(repository.library()["vision"])).asJsonObject.get(textId).toString()
        report["capabilityBefore"] = capability(node)
        report["memoryPreview"] = JsonParser.parseString(gson(repository.contextChoice(textId))).asJsonObject.get("vision").toString()
        report["loadVision"] = load(node, repository, textId)
        report["capabilityAfterLoad"] = capability(node)
        report["viewAfterLoad"] = JsonParser.parseString(gson(repository.library()["vision"])).asJsonObject.get(textId).toString()
        report["memoryLoaded"] = BenchEnv.memory()
        check(node.modelStorage.vision.unavailable() == null) { "Image input is not available: ${node.modelStorage.vision.unavailable()}" }
        if (previous != null && previous != textId) {
            report["loadPrevious"] = load(node, repository, previous)
            report["capabilityAfterRestore"] = capability(node)
            check(node.modelStorage.activeId() == previous) { "The previous model is not active again" }
        }
        report["libraryAfter"] = registry.list().map { it.displayName }
        return report
    }

    private fun gson(value: Any?) = com.google.gson.Gson().toJson(value)
    private fun capability(node: NodeRuntime): String =
        node.gateway.nativeDispatch(node.master, "GET", "/api/capabilities", "application/json", ByteArray(0)).body.let { JsonParser.parseString(it).asJsonObject.let { o -> "imageInput=${o["imageInput"]} reason=${o["imageInputReason"]}" } }

    /** The Models page's own load path (repository.load runs the model task thread); returns the task result and the load time. */
    private fun load(node: NodeRuntime, repository: AndroidModelRepository, id: String): Map<String, Any?> {
        val start = System.nanoTime(); repository.load(id)
        Thread.sleep(500)
        while (node.modelTask.state == "LOADING") Thread.sleep(500)
        return mapOf("task" to node.modelTask.view(), "seconds" to (System.nanoTime() - start) / 1e9, "notice" to node.modelStorage.loadNotice)
    }
}
