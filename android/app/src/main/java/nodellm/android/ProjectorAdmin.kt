package nodellm.android

import nodellm.core.ContextChoice
import nodellm.core.LocalModel
import nodellm.core.ModelDescriptor
import nodellm.core.ProjectorCompatibility
import nodellm.core.ProjectorMemory

/** Master-only projector management: explicit association, the Vision view of each model and the RAM numbers that include the projector. */
internal class ProjectorAdmin(private val node: NodeRuntime, private val hub: HubCatalog) {
    private val storage get() = node.modelStorage

    fun link(id: String, projectorId: String) {
        val registry = storage.registry
        storage.projectors.link(registry.get(id), registry.get(projectorId)); node.notifyUi()
    }
    /** A projector download started for a model is associated when it finishes; a refused pair stays in the library as a plain projector. */
    fun associate(projector: LocalModel, modelId: String): String = runCatching { storage.projectors.link(storage.registry.get(modelId), projector) }
        .fold({ "Projector associated with its model." }, { "Projector downloaded but not associated: ${it.message}" })
    fun unlink(id: String) { storage.registry.get(id); storage.projectors.unlink(id); node.notifyUi() }

    /** Projector files the model's own repository offers at its pinned revision: a hint from the file name only. Each file is checked by its header when it is downloaded and again when associated. */
    fun offers(id: String): Map<String, Any?> {
        val model = storage.registry.get(id); val repository = model.repository; val revision = model.revision
        if (repository == null || revision == null) return mapOf("repository" to repository, "files" to emptyList<Any>())
        @Suppress("UNCHECKED_CAST") val files = hub.variants(repository, revision)["files"] as List<Map<String, Any?>>
        return mapOf("repository" to repository, "revision" to revision, "files" to files.filter { it["supported"] == true && "mmproj" in (it["path"] as String).lowercase() })
    }

    /** Estimate-time numbers for a projector file read from a remote header (empty for a language model). */
    fun companion(descriptor: ModelDescriptor, available: Long): Map<String, Any?> = if (!descriptor.isProjector) emptyMap() else mapOf("projector" to mapOf(
        "projectorBytes" to descriptor.bytes, "encoderMarginBytes" to ProjectorMemory.encoderMarginBytes(ProjectorMemory.DEFAULT_IMAGE_TOKENS),
        "extraBytes" to ProjectorMemory.extraBytes(descriptor.bytes), "imageTokenCap" to ProjectorMemory.DEFAULT_IMAGE_TOKENS, "projectionDim" to descriptor.projectionDim,
        "projectorType" to descriptor.projectorType, "ramAvailableBytes" to available, "formula" to ProjectorMemory.FORMULA))

    /** Vision view of every language model of [records], keyed by model id. */
    fun view(records: List<LocalModel>): Map<String, Any?> {
        val links = runCatching { storage.projectors.all() }.getOrDefault(emptyList()); val projectors = records.filter { it.descriptor.isProjector }
        return records.filter { !it.descriptor.isProjector }.associate { model ->
            val pair = links.find { it.modelId == model.id }?.let { ProjectorPair.of(model, it, records, storage.registry.directory) }
            val loaded = storage.vision.loadedView(model.id)?.takeIf { pair == null || storage.vision.status?.projectorId == pair.link.projectorId }
            val state = when { loaded?.get("attached") == true -> "ATTACHED"; loaded?.get("reason") != null || pair?.problem != null -> "UNAVAILABLE"; pair != null -> "ASSOCIATED"; else -> "NONE" }
            model.id to (mapOf("state" to state, "reason" to (loaded?.get("reason") ?: pair?.problem), "loaded" to loaded,
                "projector" to pair?.record?.let { mapOf("id" to it.id, "name" to it.displayName, "bytes" to it.bytes, "sha256" to it.sha256, "repository" to it.repository,
                    "revision" to it.revision, "linkedAt" to pair.link.linkedAt, "extraBytes" to ProjectorMemory.extraBytes(it.bytes)) },
                "candidates" to projectors.map { p -> mapOf("id" to p.id, "name" to p.displayName, "bytes" to p.bytes, "reason" to ProjectorCompatibility.reason(model.descriptor, p.descriptor)) }))
        }
    }

    /** RAM including the projector for the memory preview of [id]; empty when the model has no usable association. */
    fun memory(id: String, view: Map<String, Any?>, records: List<LocalModel> = storage.registry.list()): Map<String, Any?> {
        val model = records.find { it.id == id } ?: return emptyMap()
        val pair = ProjectorPair.forModel(model, storage.projectors, storage.registry, records)?.takeIf { it.problem == null && it.record != null } ?: return emptyMap()
        return mapOf("vision" to ProjectorMemory.assess(view, pair.record!!.bytes))
    }

    /** The windows at which model [id] and its projector fit resident; above [maxContext] a load is text-only. Null without a usable association. */
    fun slider(model: LocalModel, table: (ModelDescriptor) -> ContextChoice.Choice): Map<String, Any?>? {
        val pair = ProjectorPair.forModel(model, storage.projectors, storage.registry) ?: return null
        val joint = ProjectorPair.withPair(model.descriptor, pair) ?: return mapOf("usable" to false, "reason" to pair.problem)
        val fits = table(joint).rows.filter { it.placement == ContextChoice.Placement.RAM }.map { it.context }
        // Without a KV layout for the architecture the windows are judged on weights alone: the joint fit is then not an estimate.
        val layoutKnown = table(model.descriptor).rows.firstOrNull()?.kvBytes != null
        return mapOf("usable" to true, "layoutKnown" to layoutKnown, "extraBytes" to pair.extraBytes, "fits" to fits.isNotEmpty(), "maxContext" to fits.maxOrNull(), "minContext" to fits.minOrNull(),
            "formula" to ProjectorMemory.FORMULA)
    }
}
