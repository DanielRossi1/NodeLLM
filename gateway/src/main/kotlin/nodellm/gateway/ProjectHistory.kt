package nodellm.gateway

import com.google.gson.JsonArray
import com.google.gson.JsonObject

/**
 * Previous versions of project files, kept for undo. Each replaced text keeps its own record; one index record per project
 * lists them. At most [MAX_VERSIONS_PER_FILE] per file and [MAX_BYTES] in all: the oldest entries are evicted first.
 */
internal class ProjectHistory(private val read: (String, String) -> JsonObject?, private val write: (String, String, JsonObject) -> Unit,
                              private val remove: (String, String) -> Unit, private val timestamp: (String) -> Long) {
    companion object {
        const val MAX_VERSIONS_PER_FILE = 20
        const val MAX_BYTES = 262_144
        private fun index(id: String) = "project.$id.history"
    }

    private fun entries(user: String, id: String): MutableList<JsonObject> =
        (read(user, index(id))?.getAsJsonArray("entries") ?: JsonArray()).map { it.asJsonObject }.toMutableList()

    private fun save(user: String, id: String, all: List<JsonObject>) =
        write(user, index(id), JsonObject().apply { add("entries", JsonArray().apply { all.forEach { add(it) } }) })

    /** Retained previous versions of [path], newest first. The current version is not included. */
    fun list(user: String, id: String, path: String): List<JsonObject> =
        entries(user, id).filter { it.get("path").asString == path }.sortedByDescending { it.get("version").asLong }

    fun lastVersion(user: String, id: String, path: String): Long = list(user, id, path).firstOrNull()?.get("version")?.asLong ?: 0L

    /** The newest retained version of every path, most recently replaced first; the caller decides which paths still exist. */
    fun newestPerPath(user: String, id: String): List<JsonObject> =
        entries(user, id).groupBy { it.get("path").asString }.values.map { group -> group.sortedByDescending { it.get("version").asLong }.first() }
            .sortedByDescending { it.get("at").asLong }

    fun find(user: String, id: String, path: String, version: Long): JsonObject? =
        list(user, id, path).find { it.get("version").asLong == version }

    fun contentOf(user: String, entry: JsonObject): String? = read(user, entry.get("record").asString)?.get("content")?.asString

    /** Keeps the replaced [record] of [path] as [version]. The record is already committed; eviction happens after the index save. */
    fun push(user: String, id: String, path: String, version: Long, sha: String, bytes: Long, author: String, record: String) {
        val all = entries(user, id)
        all.add(JsonObject().apply {
            addProperty("path", path); addProperty("version", version); addProperty("sha256", sha); addProperty("bytes", bytes)
            addProperty("at", timestamp(user)); addProperty("author", author); addProperty("record", record)
        })
        val evicted = ArrayList<JsonObject>()
        val ofPath = all.filter { it.get("path").asString == path }.sortedBy { it.get("version").asLong }
        for (old in ofPath.dropLast(MAX_VERSIONS_PER_FILE)) { evicted += old; all.remove(old) }
        var total = all.sumOf { it.get("bytes").asLong }
        for (oldest in all.sortedBy { it.get("at").asLong }) {
            if (total <= MAX_BYTES) break
            total -= oldest.get("bytes").asLong; evicted += oldest; all.remove(oldest)
        }
        save(user, id, all)
        evicted.forEach { runCatching { remove(user, it.get("record").asString) } }
    }

    /** Removes every retained version of the project, including records of files that were deleted or replaced. */
    fun purge(user: String, id: String) {
        entries(user, id).forEach { runCatching { remove(user, it.get("record").asString) } }
        runCatching { remove(user, index(id)) }
    }

    /** The model's proposal was made against [baseSha]; the diff runs from that retained text to [currentText]. */
    fun conflict(user: String, id: String, path: String, baseSha: String, currentVersion: Long, currentSha: String, currentText: String): ProjectConflict {
        val base = if (baseSha == ProjectBase.ABSENT) "" else list(user, id, path).find { it.get("sha256").asString == baseSha }?.let { contentOf(user, it) }
        val diff = base?.let { ProjectDiff.unified(path, it, currentText) }.orEmpty()
        val message = if (base == null) "$path changed since it was read (current version $currentVersion, sha256 $currentSha). " +
            "The version it was based on is no longer kept: read the file again before changing it."
        else "$path changed since it was read (current version $currentVersion, sha256 $currentSha). Apply the change to the " +
            "current text: read it again. Changes since the read:\n$diff"
        return ProjectConflict(message, currentVersion, currentSha, diff)
    }
}
