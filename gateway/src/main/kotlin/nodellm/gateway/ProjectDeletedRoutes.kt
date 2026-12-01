package nodellm.gateway

import com.google.gson.JsonArray
import com.google.gson.JsonObject

/**
 * GET files/deleted: paths whose text is still kept in the file history but which no longer exist in the project.
 * Each entry carries the newest retained version, the one a restore (files/restore) puts back as a new version.
 */
internal class ProjectDeletedRoutes(private val catalog: ProjectCatalog) {
    fun handle(user: String, id: String, method: String, route: String): Reply? {
        if (route != "deleted") return null
        if (method != "GET") return Reply.error(405, "METHOD_NOT_ALLOWED", "Method not supported")
        val current = catalog.get(user, id).getAsJsonArray("files").map { it.asJsonObject.get("path").asString }.toSet()
        val files = JsonArray()
        catalog.history.newestPerPath(user, id).filter { it.get("path").asString !in current }.forEach { entry ->
            files.add(JsonObject().apply {
                addProperty("path", entry.get("path").asString); addProperty("version", entry.get("version").asLong)
                addProperty("sha256", entry.get("sha256").asString); addProperty("bytes", entry.get("bytes").asLong)
                addProperty("at", entry.get("at").asLong); addProperty("author", entry.get("author").asString)
            })
        }
        return Reply.json(200, JsonObject().apply { add("files", files) })
    }
}
