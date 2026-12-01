package nodellm.android
import nodellm.gateway.result

/** Opt-in real Hub download; keeps the verified file in the master's library. */
object ModelHubSmoke {
    fun check(node: NodeRuntime): Map<String, Any> {
        val repository = node.control.modelRepository
        val search = repository.search("SmolLM2-135M-Instruct") as Map<*, *>
        check((search["repositories"] as List<*>).isNotEmpty()) { "Search returned no GGUF repositories" }
        val repo = "bartowski/SmolLM2-135M-Instruct-GGUF"
        val listing = repository.variants(repo) as Map<*, *>
        val variant = (listing["files"] as List<*>).map { it as Map<*, *> }.first {
            (it["path"] as String).endsWith("Q4_K_M.gguf") && it["supported"] == true
        }
        val hash = variant["sha256"] as String
        val resumed = DownloadResumeSmoke.check(node,HubVariant(repo,listing["revision"] as String,
            variant["path"] as String,variant["bytes"] as Long,hash,listing["license"] as? String))
        val existing = node.modelStorage.registry.list().find { it.sha256 == hash }
        if (existing == null) {
            repository.download(repo,listing["revision"] as String,variant["path"] as String)
            val deadline = System.nanoTime() + 600_000_000_000L
            while (true) {
                val state = repository.library()["download"] as ModelDownloadState
                check(state.state != "FAILED") { state.error ?: "Download fallito" }
                if (state.state == "COMPLETED") break
                check(System.nanoTime() < deadline) { "Download timeout" }; Thread.sleep(500)
            }
        }
        val model = node.modelStorage.registry.list().first { it.sha256 == hash }
        check(ModelRegistryDigest(node.modelStorage.registry.file(model.id)) == hash)
        check(model.descriptor.declaredInputs == listOf("text") && model.descriptor.quantization == "Q4_K_M")
        val estimate = repository.estimate(repo,listing["revision"] as String,variant["path"] as String,512) as Map<*,*>
        val memory = estimate["memory"] as Map<*,*>
        check(memory["estimatedBaseBytes"] != null && (memory["kvBytes"] as Long) > 0 && memory["metadataVerified"] == false)
        val originalPreset = repository.preset(model.id); val hadPreset = node.modelPresets.contains(model.id)
        val preset = originalPreset.copy(contextSize=512,threads=1,generation=nodellm.core.SamplingSettings(maximumTokens=16,temperature=0.0,seed=42))
        val active = node.modelStorage.activeId()
        try {
            val body = com.google.gson.Gson().toJson(preset).toByteArray()
            check(node.gateway.nativeDispatch(node.master,"PUT","/api/admin/models/${model.id}/preset","application/json",body).status == 200)
            check(repository.preset(model.id) == preset)
            node.modelStorage.load(model.id)
            check(node.backend.models.single().defaultGeneration == preset.generation && node.backend.models.single().contextSize == 512)
            val admitted = node.gateway.nativeDispatch(node.master,"POST","/api/jobs","application/json","{\"prompt\":\"Say hello.\"}".toByteArray())
            check(admitted.status == 202)
            val job = nodellm.gateway.JsonInput.objectFrom(admitted.body.toByteArray()).get("id").asString
            val deadline = System.nanoTime()+60_000_000_000L
            while (!node.engine.idle()) { check(System.nanoTime() < deadline); Thread.sleep(100) }
            val outcome = node.engine.result(node.master,job)!!["outcome"] as nodellm.core.GenerationOutcome
            check(outcome.completionTokens!! <= 16 && outcome.completionTokens!! > 0)
            val output = StringBuilder()
            val result = node.backend.generate(model.displayName,listOf(nodellm.core.ChatMessage("user","Say hello.")),
                nodellm.core.GenerationParameters(maximumTokens=8,temperature=0.0),{false}) { output.append(it) }
            check((result.completionTokens ?: 0) > 0 && output.isNotEmpty())
        } finally { if (hadPreset) repository.savePreset(model.id,originalPreset) else node.modelPresets.remove(model.id); if (active != null) node.modelStorage.load(active) else node.modelStorage.unload() }
        return mapOf("realHubSearch" to true,"repository" to repo,"revision" to listing["revision"].toString(),
            "bytes" to model.bytes,"sha256" to hash,"verifiedGGUFInputs" to model.descriptor.declaredInputs,
            "loadedAndGenerated" to true,"presetPersistedAndApplied" to true,"remoteHeaderEstimate" to memory,"downloadResume" to resumed,"previousModelRestored" to true,"retainedInLibrary" to true)
    }
    private fun ModelRegistryDigest(file: java.io.File) = nodellm.core.ModelRegistry.digest(file)
}
