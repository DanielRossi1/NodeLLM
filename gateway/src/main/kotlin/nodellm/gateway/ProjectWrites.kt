package nodellm.gateway

import com.google.gson.JsonObject

/**
 * Model and restore operations on project files. Callers run inside the owner lock (UserWorkspace.ownedProjects), so the
 * read, the base check and the write are one step. [seen] holds the token of each file the model read most recently.
 */
internal class ProjectWrites(private val files: ProjectFiles, private val history: ProjectHistory,
                             private val project: (String, String) -> JsonObject, private val seen: ProjectVersions) {
    private fun key(user: String, id: String, path: String) = "$user\u0000$id\u0000$path"

    /** The token bound to a model proposal: the version the model read here, else the file as it is now. */
    fun baseFor(user: String, id: String, path: String): String =
        seen.lastSeen(key(user, id, path)) ?: runCatching { files.get(user, id, path).get("sha256").asString }.getOrDefault(ProjectBase.ABSENT)

    /** Read for the model: the text, its version and its token. The token becomes the base of later proposals for this file. */
    fun read(user: String, id: String, path: String): JsonObject = files.get(user, id, path).also { seen.remember(key(user, id, path), it.get("sha256").asString) }

    fun write(user: String, id: String, path: String, text: String, baseSha: String?): JsonObject {
        val saved = files.put(user, id, path, text, currentVersion(user, id, path), "model", baseSha)
        seen.remember(key(user, id, path), ProjectBase.sha256(text))
        return saved
    }

    /** Replaces one exact passage or any other change: the base check runs before [change] sees the current text. */
    fun edit(user: String, id: String, path: String, baseSha: String?, change: (String) -> String): JsonObject {
        files.requireBase(user, id, path, baseSha)
        return write(user, id, path, change(files.get(user, id, path).get("content").asString), baseSha)
    }

    fun delete(user: String, id: String, path: String, baseSha: String?) {
        files.delete(user, id, path, currentVersion(user, id, path), baseSha)
        seen.forget(key(user, id, path))
    }

    /** Moves [from] to [to] under the owner's lock; the new path becomes the file the model may read next. */
    fun move(user: String, id: String, from: String, to: String, baseSha: String?, overwrite: Boolean): JsonObject {
        val saved = files.move(user, id, from, to, currentVersion(user, id, from), baseSha, overwrite)
        seen.forget(key(user, id, from))
        seen.remember(key(user, id, to), saved.get("afterSha").asString)
        return saved
    }

    /** Restores a retained version as a new version of the file, by the user; the text it replaces is retained too. */
    fun restore(user: String, id: String, path: String, version: Long): JsonObject {
        val entry = history.find(user, id, path, version) ?: throw NoSuchElementException("Version unavailable")
        val text = history.contentOf(user, entry) ?: error("Version data unavailable")
        return files.put(user, id, path, text, currentVersion(user, id, path), "user")
    }

    private fun currentVersion(user: String, id: String, path: String): Long =
        project(user, id).getAsJsonArray("files").map { it.asJsonObject }.find { it.get("path").asString == path }?.get("version")?.asLong ?: 0L
}
