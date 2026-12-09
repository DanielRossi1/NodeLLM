package nodellm.gateway

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.net.URLDecoder
private val VERSION = Regex("[0-9]{1,9}")

/**
 * Undo routes for project files, all under the owner lock of the caller's project (see ProjectRoutes):
 * GET files/history?path=P, GET files/version?path=P&version=N, POST files/restore {path, version}.
 */
internal class ProjectHistoryRoutes(private val catalog: ProjectCatalog) {
    companion object {
        /** Decodes "a=1&b=x%2Fy" into a map; the last value of a repeated key wins. */
        fun query(text: String): Map<String, String> = text.split('&').filter { it.isNotEmpty() }.associate {
            URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('=', ""), "UTF-8")
        }
    }

    fun handle(user: String, id: String, method: String, route: String, query: Map<String, String>, body: ByteArray): Reply? {
        val allowed = when (route) { "history", "version" -> "GET"; "restore" -> "POST"; else -> return null }
        if (method != allowed) return Reply.error(405, "METHOD_NOT_ALLOWED", "Method not supported")
        return when (route) {
            "history" -> Reply.json(200, history(user, id, path(query)))
            "version" -> Reply.json(200, version(user, id, path(query), number(query)))
            else -> {
                val fields = JsonFields(body, setOf("path", "version"))
                val saved = catalog.writes.restore(user, id, fields.string("path", 160), fields.long("version"))
                Reply.json(200, saved)
            }
        }
    }

    private fun history(user: String, id: String, path: String): JsonObject {
        val versions = JsonArray()
        catalog.history.list(user, id, path).forEach { entry ->
            versions.add(JsonObject().apply {
                addProperty("version", entry.get("version").asLong); addProperty("sha256", entry.get("sha256").asString)
                addProperty("bytes", entry.get("bytes").asLong); addProperty("at", entry.get("at").asLong)
                addProperty("author", entry.get("author").asString)
            })
        }
        return JsonObject().apply { addProperty("path", path); add("versions", versions) }
    }

    private fun version(user: String, id: String, path: String, version: Long): JsonObject {
        val entry = catalog.history.find(user, id, path, version) ?: throw NoSuchElementException("Version unavailable")
        val content = catalog.history.contentOf(user, entry) ?: error("Version data unavailable")
        return JsonObject().apply { addProperty("path", path); addProperty("version", version); addProperty("content", content) }
    }

    private fun path(query: Map<String, String>): String = (query["path"] ?: throw IllegalArgumentException("Use a path query parameter"))
        .also { require(isProjectPath(it)) { "Use a relative project path without .. or special characters" } }

    private fun number(query: Map<String, String>): Long = query["version"]?.takeIf { it.matches(VERSION) }?.toLong()
        ?: throw IllegalArgumentException("Use a version query parameter with a version number")
}
