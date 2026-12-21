package nodellm.gateway

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.util.UUID

internal open class ProjectChanged(message: String = "The file changed. Reopen it before saving.") : RuntimeException(message), ClientSafeFailure {
    override val clientMessage: String get() = message!!
}

/**
 * Immutable text records plus one atomic manifest; no host directory or executable permissions. A replaced, moved or deleted
 * text is first copied to [history], so the user can restore it; the history never shares a record with a live file.
 */
internal class ProjectFiles(private val read: (String, String) -> JsonObject?, private val write: (String, String, JsonObject) -> Unit,
                            private val remove: (String, String) -> Unit, private val project: (String, String) -> JsonObject,
                            private val save: (String, JsonObject) -> Unit, private val history: ProjectHistory) {
    private val keep = ProjectRetention(read, write, remove, history)
    fun get(user: String, id: String, path: String): JsonObject {
        path(path); val file = find(project(user, id).getAsJsonArray("files"), path) ?: throw ProjectFileNotFound(path)
        val content = textOf(user, file)
        return JsonObject().apply {
            addProperty("path", path); addProperty("content", content)
            addProperty("version", file.get("version").asLong); addProperty("sha256", ProjectBase.sha256(content))
        }
    }

    /**
     * Throws [ProjectChanged] when the file is no longer the [baseSha] version. A token for a file that no longer exists is
     * [ProjectFileNotFound] (stale), unless [create] is set: creating a file cannot lose data, so such a write goes ahead.
     */
    fun requireBase(user: String, id: String, path: String, baseSha: String?, create: Boolean = false) {
        if (baseSha == null) return
        val file = find(project(user, id).getAsJsonArray("files"), path)
        if (file == null) {
            if (create || baseSha == ProjectBase.ABSENT) return
            throw ProjectFileNotFound(path, stale = true)
        }
        val text = textOf(user, file)
        val sha = ProjectBase.sha256(text)
        if (sha != baseSha) throw history.conflict(user, id, path, baseSha, file.get("version").asLong, sha, text)
    }

    /** Saves [text] as the next version. [baseSha] (model writes and UI saves with a base) must still match the current text. */
    fun put(user: String, id: String, path: String, text: String, expected: Long, author: String = "user", baseSha: String? = null): JsonObject {
        path(path); val size = ProjectLimits.utf8Length(text)
        if (size > ProjectLimits.MAX_FILE_BYTES) throw ProjectLimit("Files are limited to 256 KiB")
        require('\u0000' !in text) { "Text files cannot contain NUL" }
        val meta = project(user, id); val files = meta.getAsJsonArray("files"); val old = find(files, path)
        if ((old?.get("version")?.asLong ?: 0L) != expected) throw ProjectChanged("The file changed (current version ${old?.get("version")?.asLong ?: 0L}). Reopen it before saving.")
        requireBase(user, id, path, baseSha, create = true)
        val before = old?.let { textOf(user, it) }.orEmpty()
        require(expected in 0 until Long.MAX_VALUE)
        require(files.none { val name = it.asJsonObject.get("path").asString; name != path && (name.startsWith("$path/") || path.startsWith("$name/")) }) { "A file conflicts with a folder path" }
        if (old == null && files.size() >= ProjectLimits.MAX_FILES) throw ProjectLimit("The 500-file project limit was reached")
        if (files.sumOf { it.asJsonObject.get("bytes").asLong } - (old?.get("bytes")?.asLong ?: 0L) + size > ProjectLimits.MAX_PROJECT_BYTES) throw ProjectLimit("The project exceeds 8 MiB")
        val version = (old?.get("version")?.asLong ?: history.lastVersion(user, id, path)) + 1
        if (old != null) keep.keep(user, id, path, old, before)
        val record = "project.$id.file.${UUID.randomUUID()}"
        write(user, record, JsonObject().apply { addProperty("path", path); addProperty("content", text) })
        val result = JsonObject().apply {
            addProperty("path", path); addProperty("bytes", size); addProperty("version", version); addProperty("record", record)
            addProperty("createdBy", old?.get("createdBy")?.asString ?: author); addProperty("updatedBy", author)
        }
        if (old == null) files.add(result) else files.set(files.indexOf(old), result)
        try { save(user, meta) } catch (error: Exception) { runCatching { remove(user, record) }; throw error }
        if (old != null) keep.release(user, old)
        val beforeSha = if (old == null) ProjectBase.ABSENT else ProjectBase.sha256(before)
        return result.deepCopy().apply {
            remove("record"); addProperty("beforeSha", beforeSha); addProperty("afterSha", ProjectBase.sha256(text))
            addProperty("diff", ProjectDiff.unified(path, before, text))
        }
    }

    /** Deletes the file after the version and base checks; its last text is kept in the history before the manifest changes. */
    fun delete(user: String, id: String, path: String, expected: Long, baseSha: String? = null) {
        path(path); val meta = project(user, id); val files = meta.getAsJsonArray("files")
        val old = find(files, path) ?: throw missing(path, baseSha)
        if (old.get("version").asLong != expected) throw ProjectChanged("The file changed. Reopen it before deleting.")
        requireBase(user, id, path, baseSha)
        keep.keep(user, id, path, old, textOf(user, old))
        files.remove(old); save(user, meta)
        keep.release(user, old)
    }

    /**
     * Moves [from] to [to] as one manifest change. The text keeps its content under the new path; the text left at [from] and,
     * with [overwrite], the text replaced at [to] both stay in the history. Without [overwrite] an existing target is refused,
     * unless it already holds the same text: then [from] is removed and its text stays in the history.
     */
    fun move(user: String, id: String, from: String, to: String, expected: Long, baseSha: String?, overwrite: Boolean): JsonObject {
        path(from); path(to); require(from != to) { "The new path is the same as the old one" }
        val meta = project(user, id); val files = meta.getAsJsonArray("files")
        val old = find(files, from) ?: throw missing(from, baseSha)
        if (old.get("version").asLong != expected) throw ProjectChanged("The file changed. Reopen it before moving.")
        requireBase(user, id, from, baseSha)
        val target = find(files, to)
        val text = textOf(user, old)
        if (target != null && !overwrite) {
            val existing = textOf(user, target)
            if (ProjectBase.sha256(existing) == ProjectBase.sha256(text)) return dropSource(user, id, meta, old, from, to, target, text)
            throw IllegalArgumentException(ProjectMoveMessages.conflict(from, to, text, existing))
        }
        require(files.none { val name = it.asJsonObject.get("path").asString; name != from && name != to && (name.startsWith("$to/") || to.startsWith("$name/")) }) { "A file conflicts with a folder path" }
        val size = ProjectLimits.utf8Length(text)
        val version = (target?.get("version")?.asLong ?: history.lastVersion(user, id, to)) + 1
        keep.keep(user, id, from, old, text)
        target?.let { keep.keep(user, id, to, it, textOf(user, it)) }
        val record = "project.$id.file.${UUID.randomUUID()}"
        write(user, record, JsonObject().apply { addProperty("path", to); addProperty("content", text) })
        val result = JsonObject().apply {
            addProperty("path", to); addProperty("bytes", size); addProperty("version", version); addProperty("record", record)
            addProperty("createdBy", old.get("createdBy")?.asString ?: "model"); addProperty("updatedBy", "model")
        }
        files.remove(old); target?.let { files.remove(it) }; files.add(result)
        try { save(user, meta) } catch (error: Exception) { runCatching { remove(user, record) }; throw error }
        keep.release(user, old); target?.let { keep.release(user, it) }
        val sha = ProjectBase.sha256(text)
        return result.deepCopy().apply {
            remove("record"); addProperty("from", from); addProperty("beforeSha", sha); addProperty("afterSha", sha)
            addProperty("replacedVersion", target?.get("version")?.asLong ?: 0L); addProperty("removedSource", false); addProperty("diff", "")
        }
    }

    /** [to] already holds the same text: only [from] leaves the manifest; its text stays in the history. */
    private fun dropSource(user: String, id: String, meta: JsonObject, old: JsonObject, from: String, to: String, target: JsonObject, text: String): JsonObject {
        keep.keep(user, id, from, old, text)
        meta.getAsJsonArray("files").remove(old); save(user, meta)
        keep.release(user, old)
        val sha = ProjectBase.sha256(text)
        return JsonObject().apply {
            addProperty("path", to); addProperty("bytes", ProjectLimits.utf8Length(text)); addProperty("version", target.get("version").asLong)
            addProperty("from", from); addProperty("beforeSha", sha); addProperty("afterSha", sha); addProperty("replacedVersion", 0L)
            addProperty("removedSource", true); addProperty("diff", "")
        }
    }

    /** A missing file named with a token that once existed is stale: the model's read was of a file that is gone. */
    private fun missing(path: String, baseSha: String?) = ProjectFileNotFound(path, stale = baseSha != null && baseSha != ProjectBase.ABSENT)
    private fun textOf(user: String, file: JsonObject): String = read(user, file.get("record").asString)?.get("content")?.asString ?: error("File data unavailable")
    private fun find(files: JsonArray, path: String): JsonObject? = files.map { it.asJsonObject }.find { it.get("path").asString == path }
    private fun path(value: String) { require(isProjectPath(value)) { "Use a relative project path without .. or special characters" } }
}
