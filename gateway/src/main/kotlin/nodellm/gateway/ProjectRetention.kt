package nodellm.gateway

import com.google.gson.JsonObject
import java.util.UUID

/**
 * Keeps replaced or deleted text in the history. The history gets its own copy of the text before the manifest changes,
 * so a failed index save leaves the live file untouched, and no record is shared by a live file and the history.
 */
internal class ProjectRetention(private val read: (String, String) -> JsonObject?, private val write: (String, String, JsonObject) -> Unit,
                                private val remove: (String, String) -> Unit, private val history: ProjectHistory) {
    /** Retains [text] as the version of [old] at [path]. If the history cannot be saved, the copy is removed and the error propagates. */
    fun keep(user: String, id: String, path: String, old: JsonObject, text: String) {
        val copy = "project.$id.file.${UUID.randomUUID()}"
        write(user, copy, JsonObject().apply { addProperty("path", path); addProperty("content", text) })
        try {
            history.push(user, id, path, old.get("version").asLong, ProjectBase.sha256(text), ProjectLimits.utf8Length(text).toLong(),
                old.get("updatedBy")?.asString ?: "user", copy)
        } catch (error: Exception) { runCatching { remove(user, copy) }; throw error }
    }

    /** Drops the record of [old] after the manifest no longer lists it; the history keeps its own copy. */
    fun release(user: String, old: JsonObject) { runCatching { remove(user, old.get("record").asString) } }
}
