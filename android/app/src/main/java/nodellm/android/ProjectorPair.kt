package nodellm.android

import nodellm.core.LocalModel
import nodellm.core.ModelDescriptor
import nodellm.core.ModelRegistry
import nodellm.core.ProjectorCompatibility
import nodellm.core.ProjectorLink
import nodellm.core.ProjectorLinks
import nodellm.core.ProjectorMemory
import java.io.File

/** A model's associated projector as the library holds it now. [problem] is null only when the stored approval still matches the file. */
internal class ProjectorPair(val link: ProjectorLink, val record: LocalModel?, val file: File?, val problem: String?) {
    /** RAM the pair adds to the text model (estimate, see [ProjectorMemory]); 0 while the pair is unusable. */
    val extraBytes: Long get() = if (problem == null && record != null) ProjectorMemory.extraBytes(record.bytes) else 0L

    /** SHA-256 of the file against the approved one: read once per file version and process, so a load does not hash 400 MiB each time. */
    fun contentProblem(): String? {
        val file = file ?: return problem; val stamp = file.length() to file.lastModified()
        if (verified[file.name] == Triple(stamp.first, stamp.second, link.projectorSha256)) return null
        if (ModelRegistry.digest(file) != link.projectorSha256) return "The projector file changed after it was approved (SHA-256 differs); associate it again."
        verified[file.name] = Triple(stamp.first, stamp.second, link.projectorSha256); return null
    }

    companion object {
        private val verified = java.util.concurrent.ConcurrentHashMap<String, Triple<Long, Long, String>>()
        /** Null when the model has no association; a broken one is returned with its reason, so a load never fails because of it. */
        fun forModel(model: LocalModel, links: ProjectorLinks, registry: ModelRegistry, records: List<LocalModel> = registry.list()): ProjectorPair? {
            val link = try { links.get(model.id) ?: return null } catch (error: Exception) {
                return ProjectorPair(ProjectorLink(model.id, "", "0".repeat(64), 1, "import", null, null, null, null, 1, 0), null, null, error.message) }
            return of(model, link, records, registry.directory)
        }
        fun of(model: LocalModel, link: ProjectorLink, records: List<LocalModel>, directory: File): ProjectorPair {
            val record = records.find { it.id == link.projectorId }
                ?: return ProjectorPair(link, null, null, "The associated projector is no longer in the library.")
            val file = File(directory, record.fileName)
            val problem = when {
                record.sha256 != link.projectorSha256 || record.bytes != link.projectorBytes -> "The projector file changed after it was approved; associate it again."
                !file.isFile -> "The projector file is missing."
                file.length() != link.projectorBytes -> "The projector file changed after it was approved; associate it again."
                else -> ProjectorCompatibility.reason(model.descriptor, record.descriptor)
            }
            return ProjectorPair(link, record, file, problem)
        }
        /** A descriptor whose weights include the pair, so every planner charges the projector and encoder like resident weights. */
        fun withPair(descriptor: ModelDescriptor, pair: ProjectorPair?): ModelDescriptor? =
            pair?.takeIf { it.problem == null }?.let { descriptor.copy(bytes = descriptor.bytes + it.extraBytes) }
    }
}
