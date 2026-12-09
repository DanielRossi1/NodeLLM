package nodellm.core

import com.google.gson.Gson
import java.io.File
import java.nio.file.Files
import java.util.UUID

private fun text(width: Int, architecture: String = "qwen3") = linkedMapOf<String, Any>("general.architecture" to architecture, "general.name" to "text",
    "general.file_type" to 15, "$architecture.block_count" to 2, "$architecture.embedding_length" to width, "$architecture.context_length" to 4096,
    "$architecture.attention.head_count" to 16, "$architecture.attention.head_count_kv" to 8, "$architecture.attention.key_length" to 128, "$architecture.attention.value_length" to 128,
    "tokenizer.ggml.model" to "gpt2")
private fun clip(width: Int, vision: Boolean = true) = linkedMapOf<String, Any>("general.architecture" to "clip", "general.name" to "projector",
    "general.file_type" to 7, "clip.has_vision_encoder" to vision, "clip.vision.projection_dim" to width, "clip.projector_type" to "qwen3vl_merger")

/** Projector association: header compatibility, SHA/provenance storage, atomic file, cleanup on removal, descriptor migration, RAM formula. */
fun main() {
    val root = Files.createTempDirectory("projector-checks").toFile()
    try {
        fun weights(fields: Map<String, Any>) = GgufTestFile.write(File(root, "model-${UUID.randomUUID()}.gguf"), fields, emptyList())
        val registry = ModelRegistry(root)
        val model = registry.register(weights(text(2048)), "Text model", "a".repeat(64))
        val projector = registry.register(weights(clip(2048)), "mmproj-X-Q8_0.gguf", "b".repeat(64), "Qwen/Qwen3-VL-2B-Instruct-GGUF", "c".repeat(40), "mmproj-X-Q8_0.gguf", "apache-2.0")
        // Header reading: the projector is told apart by its architecture, never by its name.
        check(projector.descriptor.isProjector && projector.descriptor.projectionDim == 2048L && projector.descriptor.projectorType == "qwen3vl_merger") { "${projector.descriptor}" }
        check(model.descriptor.embeddingLength == 2048L && !model.descriptor.isProjector && model.descriptor.notLoadable == null)
        val renamed = registry.register(weights(text(2048)), "mmproj-looks-like-a-projector.gguf")
        check(!renamed.descriptor.isProjector) { "a file name must not make a projector" }
        // Compatibility refusals carry a reason.
        val wide = registry.register(weights(text(1536)), "Narrow model")
        check(ProjectorCompatibility.reason(model.descriptor, projector.descriptor) == null)
        check(ProjectorCompatibility.reason(wide.descriptor, projector.descriptor)!!.contains("2048") && ProjectorCompatibility.reason(wide.descriptor, projector.descriptor)!!.contains("1536"))
        check(ProjectorCompatibility.reason(model.descriptor, model.descriptor)!!.contains("not a vision projector"))
        check(ProjectorCompatibility.reason(projector.descriptor, projector.descriptor)!!.isNotEmpty())
        val noEncoder = registry.register(weights(clip(2048, vision = false)), "audio only")
        check(ProjectorCompatibility.reason(model.descriptor, noEncoder.descriptor)!!.contains("no vision encoder"))
        // Link: stored with SHA and provenance; a refused pair stores nothing.
        val links = ProjectorLinks(root)
        check(links.all().isEmpty() && !File(root, "projectors.json").exists())
        check(runCatching { links.link(wide, projector) }.exceptionOrNull() is IllegalArgumentException && links.all().isEmpty())
        val link = links.link(model, projector) { 42L }
        check(link.projectorSha256 == "b".repeat(64) && link.repository == "Qwen/Qwen3-VL-2B-Instruct-GGUF" && link.revision == "c".repeat(40) &&
            link.source == "huggingface" && link.linkedAt == 42L && link.projectionDim == 2048L) { "$link" }
        check(links.get(model.id) == link && links.get(wide.id) == null && !File(root, "projectors.partial").exists())
        check(links.link(model, projector).linkedAt >= 42 && links.all().size == 1) // one projector per model: replaced
        // Removal of either side drops the link and nothing else.
        val before = registry.list().size
        links.forget(projector.id); check(links.all().isEmpty() && registry.list().size == before)
        links.link(model, projector); links.unlink(model.id); check(links.all().isEmpty())
        File(root, "projectors.json").writeText("{broken")
        check(runCatching { links.all() }.exceptionOrNull().let { it is ModelDataUnavailable && it.resource == ModelDataResource.PROJECTOR })
        File(root, "projectors.json").delete()
        // Migration: a record saved at descriptor version 7 keeps its identity and gains the new fields; the library file is rewritten once.
        val old = model.copy(descriptor = model.descriptor.copy(embeddingLength = null, projectionDim = null), descriptorVersion = 7)
        val oldProjector = projector.copy(descriptor = projector.descriptor.copy(projectionDim = null, projectorType = null), descriptorVersion = 7)
        File(root, "library.json").writeText(Gson().toJson(listOf(old, oldProjector)))
        val migrated = ModelRegistry(root).list()
        check(migrated.map { it.id } == listOf(old.id, oldProjector.id) && migrated.all { it.descriptorVersion == ModelRegistry.DESCRIPTOR_VERSION })
        check(migrated[0].sha256 == old.sha256 && migrated[0].displayName == old.displayName && migrated[0].descriptor.embeddingLength == 2048L)
        check(migrated[1].repository == oldProjector.repository && migrated[1].descriptor.projectionDim == 2048L)
        // RAM formula: 424 MiB file + 110 MiB + 0.625 MiB * 256 tokens = 694 MiB; the cap scales it.
        val file = 424L shl 20
        check(ProjectorMemory.extraBytes(file) == file + (110L shl 20) + 160L * (1L shl 20)) { "${ProjectorMemory.extraBytes(file)}" }
        check(ProjectorMemory.extraBytes(file, 512) - ProjectorMemory.extraBytes(file, 256) == 160L shl 20)
        check(runCatching { ProjectorMemory.extraBytes(file, 8) }.isFailure && runCatching { ProjectorMemory.extraBytes(0) }.isFailure)
        val base = ModelMemory.estimate(model.descriptor, 2048, 4L shl 30, true, KvCacheMode.F16, totalBytes = 6L shl 30)
        val view = ProjectorMemory.assess(base.assessment(), file)
        check(view["fit"] == "LIKELY_FITS" && view["estimate"] == true && (view["extraBytes"] as Long) == ProjectorMemory.extraBytes(file)) { "$view" }
        val tight = ModelMemory.estimate(model.descriptor, 2048, base.estimatedRequiredBytes!! + (300L shl 20), true, KvCacheMode.F16)
        check(ProjectorMemory.assess(tight.assessment(), file)["fit"] == "INSUFFICIENT") { "the pair needs more than the text model alone" }
        println("Projector checks passed: header compatibility, SHA and provenance, removal, migration, RAM formula")
    } finally { root.deleteRecursively() }
}
