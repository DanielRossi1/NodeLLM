package nodellm.gateway

import nodellm.core.SkillLibrary

internal class SkillAdminRoutes(private val library: SkillLibrary?, private val control: NodeControl? = null, private val builtin: ()->List<Map<String,String>> = { emptyList() }) {
    fun handle(method: String, path: String, body: ByteArray): Reply? {
        if (path != "/api/admin/skills" && !path.startsWith("/api/admin/skills/")) return null
        val skills = library ?: return Reply.error(503, "SKILLS_UNAVAILABLE", "Skills library unavailable")
        // Node skills (packaged or model-created) by name: full text to read, deletion only for model-created ones.
        if (path.startsWith("/api/admin/skills/node/")) {
            // GET /node/{name}; DELETE /node/{owner}/{name}, where owner is "shared" or the user id shown in the listing.
            val segments = path.removePrefix("/api/admin/skills/node/").split('/')
            val name = segments.last(); require(name.matches(Regex("[a-z][a-z0-9-]{0,47}")))
            val node = control ?: return Reply.error(503, "SKILLS_UNAVAILABLE", "Skills unavailable")
            return when {
                method == "GET" && segments.size == 1 -> Reply.json(200, mapOf("name" to name, "content" to node.skillText(name)))
                method == "DELETE" && segments.size == 2 -> {
                    val owner = ModelSkills.ownerOf(segments[0])
                    if (node.forgetModelSkill(owner, name)) Reply.json(200, mapOf("deleted" to true))
                    else Reply.error(404, "NOT_FOUND", "Only skills created by the model can be deleted")
                }
                method == "DELETE" -> Reply.error(400, "OWNER_REQUIRED", "Name the skill owner: shared or the user's id.")
                else -> Reply.error(405, "METHOD_NOT_ALLOWED", "Method not supported")
            }
        }
        val id = path.removePrefix("/api/admin/skills/").takeIf { path != "/api/admin/skills" }
        id?.let { java.util.UUID.fromString(it) }
        return when {
            id == null && method == "GET" -> Reply.json(200, mapOf("skills" to skills.list(), "builtinSkills" to builtin(), "maximumEnabledCharacters" to 1536))
            (id == null && method == "POST") || (id != null && method == "PUT") -> {
                val data = JsonFields(body, setOf("name", "source", "content", "enabled"))
                val raw = JsonInput.objectFrom(body).get("enabled")
                require(raw.isJsonPrimitive && raw.asJsonPrimitive.isBoolean)
                Reply.json(200, skills.save(id, data.string("name", 64), data.string("source", 256), data.string("content", 1536), raw.asBoolean))
            }
            id != null && method == "DELETE" -> { skills.remove(id); Reply.json(200, mapOf("deleted" to true)) }
            else -> Reply.error(405, "METHOD_NOT_ALLOWED", "Method not supported")
        }
    }
}
