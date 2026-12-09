package nodellm.gateway

import java.io.File
import nodellm.core.*

/** Synthetic repository; only the core calculations and registry/header reads are production code. */
class HybridApiRepository(val directory: File, private val fixture: File) : ModelRepository {
    val registry = ModelRegistry(directory)
    val freeBytes = 1L shl 30
    var mode = "fresh"
    var reads = 0
    val modes = listOf("fresh", "recurrent", "legacy", "unknown")
    private fun descriptor(): ModelDescriptor = when (mode) {
        "fresh" -> ModelDescriptor.inspect(fixture)
        "recurrent" -> ModelDescriptor.inspect(File(fixture.parentFile, "mask-all-recurrent.gguf"))
        "legacy" -> registry.list().single().descriptor
        "unknown" -> ModelDescriptor.inspect(fixture).copy(hybrid = HybridLayout.UNKNOWN)
        else -> error("Unknown synthetic case")
    }
    override fun library(): Map<String, Any?> {
        reads++
        return mapOf("models" to listOf(registry.list().single().copy(descriptor = descriptor())))
    }
    override fun memory(id: String, context: Int, cache: nodellm.core.KvFormat, streaming: Boolean): Any {
        reads++
        val model = descriptor()
        require(KvFormatRules.unsupportedReason(model, cache) == null)
        val memory = ModelFit.assess(ModelMemory.estimate(model, context, freeBytes, true, cache, streamed = streaming))
        return memory + ("automatic" to AutomaticLimits.compute(model, cache, freeBytes, null, streaming))
    }
    override fun estimate(repository: String, revision: String, path: String, context: Int): Any {
        reads++
        val model = descriptor()
        return mapOf("descriptor" to model, "memory" to ModelFit.assess(ModelMemory.estimate(model, context, freeBytes, false)))
    }
    override fun search(query: String): Any = error("Mutation/unexpected path")
    override fun variants(repository: String): Any = error("Mutation/unexpected path")
    override fun download(repository: String, revision: String, path: String): Any = error("Mutation")
    override fun pauseDownload(): Any = error("Mutation")
    override fun resumeDownload(): Any = error("Mutation")
    override fun cancelDownload(): Any = error("Mutation")
    override fun load(id: String): Unit = error("Mutation")
    override fun unload(): Unit = error("Mutation")
    override fun remove(id: String): Unit = error("Mutation")
}
