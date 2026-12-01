package nodellm.gateway

import com.google.gson.JsonObject
import nodellm.core.Identity
import java.security.MessageDigest

/**
 * Concurrency token of a project file: the SHA-256 (hex) of its UTF-8 text. [ABSENT] means the file does not exist.
 * The server binds the token to each model write, edit and delete; the model cannot supply or change it.
 */
internal object ProjectBase {
    const val BASE_SHA = "baseSha"
    const val ABSENT = ""
    /** Tools protected by the base token: the file must still be the version the model read or proposed against. */
    val writes = setOf(ProjectWriteTool.NAME, ProjectEditTool.NAME, ProjectDeleteTool.NAME, ProjectMoveTool.NAME)
    fun sha256(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
        .joinToString("") { "%02x".format(it.toInt() and 255) }
    /** Run arguments with the server-bound token of a project write: the version the model read, never a model argument. */
    fun bound(workspace: UserWorkspace?, identity: Identity, tool: String, arguments: Map<String, String>): Map<String, String> {
        if (workspace == null || tool !in writes) return arguments.toMap()
        val base = workspace.ownedProjects(identity.userId) { it.baseFor(identity.userId, arguments.getValue("project"), arguments.getValue("path")) }
        return arguments.toMap() + (BASE_SHA to base)
    }
    /** Names the server adds to a project write itself, beyond the node-tool bindings: the base token. */
    fun boundNames(tool: String): Set<String> = if (tool in writes) setOf(BASE_SHA) else emptySet()
    /** Arguments as the model wrote them; the server-bound token is not part of the model's arguments. */
    fun modelArguments(arguments: Map<String, String>): Map<String, String> = arguments - BASE_SHA
}

/** Thrown when the file is no longer the version the model read: the message carries the change for a retry. */
internal class ProjectConflict(message: String, val currentVersion: Long, val currentSha: String, val diff: String) : ProjectChanged(message)

/** Latest file token seen by a model read, keyed by owner, project and path. Bounded and kept in memory only. */
internal class ProjectVersions(private val limit: Int = 256) {
    private val seen = object : LinkedHashMap<String, String>(16, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > limit
    }
    @Synchronized fun remember(key: String, sha: String) { seen[key] = sha }
    /** The file at [key] was deleted or moved away: a token remembered for it no longer describes any file. */
    @Synchronized fun forget(key: String) { seen.remove(key) }
    @Synchronized fun lastSeen(key: String): String? = seen[key]
}

/** Tool results for project writes: a JSON object for the model, with the diff capped by [ProjectDiff]. */
internal object ProjectOutput {
    private val gson = ModelJson.gson
    fun saved(message: String, saved: JsonObject): ToolExecution {
        val path = saved.get("path").asString; val version = saved.get("version").asLong; val bytes = saved.get("bytes").asLong
        val output = JsonObject().apply {
            addProperty("message", message); addProperty("path", path); addProperty("version", version)
            addProperty("beforeSha", saved.get("beforeSha").asString); addProperty("afterSha", saved.get("afterSha").asString)
            addProperty("diff", saved.get("diff").asString)
        }
        // The model gets the outcome and the content hash only: it wrote the content itself, and the diff stays in the UI record.
        val forModel = JsonObject().apply {
            addProperty("message", message); addProperty("path", path); addProperty("version", version)
            addProperty("afterSha", saved.get("afterSha").asString)
        }
        // "created": the write made a file that did not exist; progress rules use it to tell model-made files from the user's.
        val created = saved.get("beforeSha").asString == ProjectBase.ABSENT
        // The hashes let a later Undo check that the file still holds the text this change wrote, without trusting a version number alone.
        val hashes = mapOf("beforeSha" to saved.get("beforeSha").asString, "afterSha" to saved.get("afterSha").asString)
        return ToolExecution(gson.toJson(output), metadata = mapOf("path" to path, "version" to version, "bytes" to bytes, "created" to created) + hashes,
            modelOutput = gson.toJson(forModel))
    }
    fun conflict(error: ProjectConflict, path: String): ToolExecution {
        val output = JsonObject().apply {
            addProperty("error", "conflict"); addProperty("message", error.message); addProperty("path", path)
            addProperty("currentVersion", error.currentVersion); addProperty("currentSha256", error.currentSha); addProperty("diff", error.diff)
        }
        return ToolExecution(gson.toJson(output), failed = true, metadata = mapOf("path" to path))
    }
}
