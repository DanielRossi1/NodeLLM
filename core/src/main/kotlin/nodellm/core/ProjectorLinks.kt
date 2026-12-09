package nodellm.core

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.File
import java.io.FileOutputStream

/**
 * The master's explicit association of one language model with one projector. It stores the projector's SHA-256 and
 * provenance as they were when the pair was approved; a load attaches the projector only if the library file still has them.
 */
data class ProjectorLink(val modelId: String, val projectorId: String, val projectorSha256: String, val projectorBytes: Long,
                         /** "huggingface" (downloaded by the app) or "import" (picked on the phone). */
                         val source: String, val repository: String?, val revision: String?, val remotePath: String?,
                         val license: String?, val projectionDim: Long, val linkedAt: Long)

/** library-adjacent store `projectors.json`: one atomic file, at most one projector per model. Models and projector files are never touched. */
class ProjectorLinks(private val directory: File) {
    private val gson = Gson()
    private val file = File(directory, "projectors.json")
    private val lock = Any()

    fun all(): List<ProjectorLink> = synchronized(lock) {
        if (!file.exists()) return@synchronized emptyList()
        ModelData.read(file, ModelDataResource.PROJECTOR, MAXIMUM_BYTES) { text ->
            val list = gson.fromJson<List<ProjectorLink>?>(text, object : TypeToken<List<ProjectorLink>>() {}.type)
            require(list != null && list.size <= MAXIMUM_LINKS && list.map { it.modelId }.distinct().size == list.size) { "Invalid projector links" }
            require(list.all { it.projectorSha256.matches(Regex("[a-f0-9]{64}")) && it.projectorBytes > 0 && it.projectionDim > 0 })
            list
        }
    }
    fun get(modelId: String): ProjectorLink? = all().find { it.modelId == modelId }

    /** Checks the header compatibility, then replaces the model's link; throws [IllegalArgumentException] with the reason when refused. */
    fun link(model: LocalModel, projector: LocalModel, clock: () -> Long = System::currentTimeMillis): ProjectorLink {
        ProjectorCompatibility.reason(model.descriptor, projector.descriptor)?.let { throw IllegalArgumentException(it) }
        val link = ProjectorLink(model.id, projector.id, projector.sha256, projector.bytes, if (projector.repository != null) "huggingface" else "import",
            projector.repository, projector.revision, projector.remotePath, projector.license, projector.descriptor.projectionDim!!, clock())
        synchronized(lock) { save(all().filter { it.modelId != model.id } + link) }
        return link
    }
    fun unlink(modelId: String) = synchronized(lock) { save(all().filter { it.modelId != modelId }) }
    /** Drops every link that names [id] as model or as projector (a removed library entry). */
    fun forget(id: String) = synchronized(lock) { val rest = all().filter { it.modelId != id && it.projectorId != id }; if (file.exists()) save(rest) }

    private fun save(links: List<ProjectorLink>) {
        check(directory.isDirectory || directory.mkdirs())
        val partial = File(directory, "projectors.partial")
        val bytes = gson.toJson(links).toByteArray(); require(bytes.size <= MAXIMUM_BYTES) { "Projector links exceed their storage limit" }
        FileOutputStream(partial).use { it.write(bytes); it.fd.sync() }
        check(partial.renameTo(file)) { "Could not save the projector association" }
    }
    companion object { const val MAXIMUM_LINKS = 100; const val MAXIMUM_BYTES = 65_536L }
}
