package nodellm.gateway

import nodellm.core.Identity
import nodellm.core.SkillRegistryInvalid
import java.util.regex.Pattern

/**
 * `/api/skills…` and `/api/chats/{id}/skills`: each identity lists, reads and changes only its own skills and copies, and
 * selects skills per chat. Packaged guides can be copied and reset, never edited; no route grants a permission.
 */
class SkillRoutes(val builtin: BuiltinSkills, private val learned: ModelSkills, private val overrides: SkillOverrides,
                  private val chats: ChatSkillStore, private val ownsChat: (Identity, String) -> Boolean,
                  private val defaultsOff: (Identity) -> Set<String>, private val clock: () -> Long = System::currentTimeMillis) {
    fun handle(identity: Identity, method: String, path: String, type: String?, body: ByteArray): Reply? {
        val chat = CHAT_SKILLS.matcher(path).takeIf { it.matches() }?.group(1)
        if (chat == null && path != "/api/skills" && !path.startsWith("/api/skills/")) return null
        if ("inference:submit" !in identity.scopes) return Reply.error(403, "SCOPE_REQUIRED", "The key cannot use skills.")
        if (method in setOf("POST", "PUT") && type?.substringBefore(';') != "application/json") return Reply.error(415, "JSON_REQUIRED", "JSON is required.")
        if (body.size > 65_536) return Reply.error(413, "BODY_TOO_LARGE", "Request exceeds the 64 KiB limit.")
        return try {
            if (chat != null) chatSkills(identity, method, chat, body) else skillRoute(identity, method, path.removePrefix("/api/skills").trim('/'), body)
        } catch (_: NoSuchElementException) { missing()
        } catch (error: IllegalStateException) { Reply.error(409, "SKILL_LIMIT", error.message ?: "Skill storage limit reached.")
        } catch (error: SkillRegistryInvalid) { Reply.error(503, "SKILLS_DAMAGED", error.message ?: "Skill storage is unavailable.")
        } catch (error: IllegalArgumentException) { Reply.error(400, "INVALID_SKILL", error.message ?: "Invalid skill.") }
    }

    /** The skills this turn may use, or null (no restriction) when the node's policy does not offer skills.read to the turn: the index
     *  then stays as it was, so the warm-up prefix keeps matching. [requested] is the composer's selection; null means the user's default
     *  (every allowed skill, minus those left off in the profile). */
    fun selection(identity: Identity, requested: List<String>?, usable: Boolean): Set<String>? {
        if (!usable) return null
        return builtin.selectable(identity, requested ?: (builtin.selectable(identity, null) - defaultsOff(identity)).toList())
    }
    /** The prompt index of [identity] for a turn with [selected] skills (null: all allowed). */
    fun index(identity: Identity, selected: Set<String>?): String = builtin.index(identity, selected)
    /** Remembers a chat's selection when the owner really owns the chat; a foreign or deleted chat is simply not remembered. */
    fun remember(identity: Identity, chat: String, selected: Set<String>) {
        if (ownsChat(identity, chat)) {
            chats.removeMissing(identity.userId) { ownsChat(identity, it) }
            chats.put(identity.userId, chat, selected.sorted(), clock())
        }
    }
    /** The request with the text of every `@name` the latest user message mentions and the turn may use. */
    fun preload(identity: Identity, request: GenerationRequest, selected: Set<String>?): GenerationRequest = SkillMentions.apply(builtin, identity, request, selected)
    /** The selection saved for [chat] of the owner, or null when the chat has none yet. */
    fun saved(identity: Identity, chat: String): List<String>? = chats.get(identity.userId, chat)

    private fun chatSkills(identity: Identity, method: String, chat: String, body: ByteArray): Reply {
        if (!ownsChat(identity, chat)) return missing()
        return when (method) {
            "GET" -> Reply.json(200, mapOf("skills" to saved(identity, chat)))
            "PUT" -> {
                val names = JsonFields(body, setOf("skills")).data.get("skills")?.let { SkillSelection.parse(it) } ?: throw IllegalArgumentException("skills must be a list")
                val allowed = builtin.selectable(identity, names)
                require(allowed.size == names.size) { "Unknown or unavailable skill in the selection" }
                chats.removeMissing(identity.userId) { ownsChat(identity, it) }
                chats.put(identity.userId, chat, names.sorted(), clock())
                Reply.json(200, mapOf("skills" to names.sorted()))
            }
            else -> Reply.error(405, "METHOD_NOT_ALLOWED", "Unsupported skill operation.")
        }
    }

    private fun skillRoute(identity: Identity, method: String, rest: String, body: ByteArray): Reply = when {
        rest.isEmpty() && method == "GET" -> Reply.json(200, listing(identity))
        rest.startsWith("own/") && method == "PUT" -> Reply.json(200, saveOwn(identity, name(rest.removePrefix("own/")), body))
        rest.startsWith("own/") && method == "DELETE" -> remove(learned.remove(name(rest.removePrefix("own/")), identity.userId))
        rest.startsWith("custom/") && method == "PUT" -> Reply.json(200, customize(identity, name(rest.removePrefix("custom/")), body))
        rest.startsWith("custom/") && method == "DELETE" -> remove(overrides.reset(identity.userId, name(rest.removePrefix("custom/"))))
        NAME.matcher(rest).matches() && method == "GET" -> Reply.json(200, detail(identity, rest) ?: throw NoSuchElementException())
        else -> Reply.error(405, "METHOD_NOT_ALLOWED", "Unsupported skill operation.")
    }
    private fun name(value: String): String { require(NAME.matcher(value).matches()) { "Use a short name of lowercase letters, digits and hyphens" }; return value }
    private fun remove(removed: Boolean): Reply = if (removed) Reply.json(200, mapOf("deleted" to true)) else missing()

    /** Legacy copy records fail alone: a damaged copies registry must not hide the learned user skills. */
    private fun copiesOf(identity: Identity): Set<String> = try { overrides.forOwner(identity.userId).keys } catch (_: SkillRegistryInvalid) { emptySet() }
    private fun listing(identity: Identity): Map<String, Any> {
        val copies = copiesOf(identity)
        return mapOf("skills" to builtin.visible(identity).map { entry(identity, it, copies) },
            "defaultsOff" to defaultsOff(identity).sorted(), "packaged" to builtin.skills.map { it.name })
    }
    private fun entry(identity: Identity, skill: BuiltinSkills.Skill, copies: Set<String>): Map<String, Any> = mapOf(
        "name" to skill.name, "description" to skill.description, "source" to source(skill), "customized" to (skill.name in copies),
        "defaultOn" to (skill.name !in defaultsOff(identity)))
    private fun source(skill: BuiltinSkills.Skill): String = when {
        skill.owner != null -> "own"
        skill.name in builtin.reserved() -> "packaged"
        else -> "shared"
    }
    /** One skill with its full text, as the Skills page edits it; a name the user cannot see is not found. */
    private fun detail(identity: Identity, name: String): Map<String, Any>? {
        val skill = builtin.visible(identity).find { it.name == name } ?: return null
        return mapOf("name" to name, "source" to source(skill), "customized" to (name in copiesOf(identity)),
            "description" to skill.description, "content" to skill.body)
    }
    private fun saveOwn(identity: Identity, name: String, body: ByteArray): Map<String, Any> {
        val fields = JsonFields(body, setOf("description", "content"))
        val description = fields.string("description", 300); val content = fields.string("content", 16_384)
        ModelSkills.validate(name, description, content)
        val replaced = learned.save(ModelSkills.Entry(name, description, content, clock(), identity.userId, identity.userId), builtin.reserved())
        return mapOf("name" to name, "replaced" to replaced)
    }
    private fun customize(identity: Identity, name: String, body: ByteArray): Map<String, Any> {
        require(name in builtin.reserved()) { "Only packaged skills can be customized" }
        val fields = JsonFields(body, setOf("description", "content"))
        val description = fields.string("description", 300); val content = fields.string("content", 16_384)
        // Same rules as a learned skill: a multi-line description would corrupt the generated frontmatter of the copy.
        ModelSkills.validate(name, description, content)
        val skill = overrides.save(identity.userId, name, description, content, clock())
        return mapOf("name" to name, "customized" to true, "description" to skill.description)
    }
    private fun missing() = Reply.error(404, "NOT_FOUND", "Skill unavailable.")

    companion object {
        private val NAME = Pattern.compile("[a-z][a-z0-9-]{0,47}")
        private val CHAT_SKILLS = Pattern.compile("/api/chats/([0-9a-fA-F-]{36})/skills")
    }
}
