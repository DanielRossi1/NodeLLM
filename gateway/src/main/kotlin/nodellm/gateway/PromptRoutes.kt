package nodellm.gateway

import nodellm.core.Identity

/** `/api/prompts…`: each identity sees and changes only its own saved prompts and presets. */
class PromptRoutes(private val prompts: PromptStore) {
    fun handle(identity: Identity, method: String, path: String, type: String?, body: ByteArray): Reply? {
        if (path != "/api/prompts" && !path.startsWith("/api/prompts/")) return null
        if ("inference:submit" !in identity.scopes) return Reply.error(403, "SCOPE_REQUIRED", "The key cannot use the prompt library.")
        if (method in setOf("POST", "PUT") && type?.substringBefore(';') != "application/json") return Reply.error(415, "JSON_REQUIRED", "JSON is required.")
        if (body.size > 65_536) return Reply.error(413, "BODY_TOO_LARGE", "Request exceeds the 64 KiB limit.")
        val user = identity.userId
        val id = path.removePrefix("/api/prompts").trim('/').takeIf { it.isNotEmpty() }
        return try {
            when {
                id == null && method == "GET" -> Reply.json(200, mapOf("prompts" to prompts.list(user)))
                id == null && method == "POST" -> Reply.json(201, save(user, null, body))
                id != null && method == "GET" -> prompts.get(user, id)?.let { Reply.json(200, it) } ?: missing()
                id != null && method == "PUT" -> Reply.json(200, save(user, id, body))
                id != null && method == "DELETE" -> if (prompts.delete(user, id)) Reply.json(200, mapOf("deleted" to true)) else missing()
                else -> Reply.error(405, "METHOD_NOT_ALLOWED", "Unsupported prompt operation.")
            }
        } catch (_: NoSuchElementException) { missing()
        } catch (error: IllegalStateException) { Reply.error(409, "PROMPT_LIMIT", error.message ?: "Library limit reached.")
        } catch (error: RuntimeException) { Reply.error(400, "INVALID_PROMPT", "Invalid title (up to 80 characters), text (up to 8000) or parameters.") }
    }

    private fun save(user: String, id: String?, body: ByteArray): Any {
        val fields = JsonFields(body, setOf("title", "text"), optional = setOf("parameters"))
        val parameters = fields.data.get("parameters")?.takeUnless { it.isJsonNull }?.also { require(it.isJsonObject) }?.asJsonObject
        return prompts.save(user, id, fields.string("title", 80), fields.string("text", 8000), parameters)
    }
    private fun missing() = Reply.error(404, "PROMPT_NOT_FOUND", "Prompt not found.")
}
