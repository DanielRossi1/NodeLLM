package nodellm.gateway

import nodellm.core.Identity
import nodellm.core.ModelTool
import nodellm.core.SkillRegistryInvalid
private val SKILL_NAME = Regex("[a-z][a-z0-9-]{0,47}")

/**
 * Optional packaged guides plus learned user skills. No packaged guides are shipped in the product: their rules live
 * in the system harness. Only a short index enters the prompt; the model reads a skill's full text with [NAME] when a
 * task matches. [read] loads a packaged file by name when a host supplies one.
 */
class BuiltinSkills(private val learned: ModelSkills? = null, private val overrides: SkillOverrides? = null,
                    private val read: (String) -> String?) {
    /** [owner] is null for packaged and shared skills; a client's private skill carries its user id. */
    data class Skill(val name: String, val description: String, val body: String, val owner: String? = null)

    private val indexNames: List<String> by lazy {
        (read("skills/index.txt") ?: "").lines().map { it.trim() }.filter { it.matches(SKILL_NAME) }
    }
    /** The packaged guides as shipped. Users see their own copies through [packaged]. */
    val skills: List<Skill> by lazy { indexNames.take(LISTED).mapNotNull { name -> read("skills/$name.md")?.let { parse(name, it) } } }
    /** Packaged names beyond the listed ones: never loaded, so the prompt index says how many are left out. */
    private val omitted: Int get() = maxOf(0, indexNames.size - LISTED)

    /** Packaged guides as [identity] sees them: its own copy replaces a packaged guide of the same name, for it alone. */
    fun packaged(identity: Identity): List<Skill> {
        // A damaged copy registry must not take down generations: the packaged guides remain available.
        val copies = try { overrides?.forOwner(identity.userId) ?: emptyMap() } catch (_: SkillRegistryInvalid) { emptyMap() }
        return skills.map { copies[it.name] ?: it }
    }
    /** Node-wide view for Administration: packaged skills first, then every skill the model created and the master approved. */
    fun all(): List<Skill> = skills + fromLearned { it.list() }
    /** What [identity] may see: packaged skills (its own copies), shared model skills and its own private ones. */
    fun visible(identity: Identity): List<Skill> = packaged(identity) + fromLearned { it.visible(identity) }
    // A damaged learned registry must not take down every generation; packaged skills remain available.
    private fun fromLearned(read: (ModelSkills) -> List<ModelSkills.Entry>): List<Skill> = try {
        learned?.let(read)?.map { Skill(it.name, it.description, it.body, it.owner) } ?: emptyList()
    } catch (_: SkillRegistryInvalid) { emptyList() }
    fun reserved(): Set<String> = (skills.map { it.name } + indexNames).toSet()

    /** The visible skills the turn may use: all of them when [selected] is null, otherwise only the selected names. */
    fun available(identity: Identity, selected: Set<String>? = null): List<Skill> = visible(identity).filter { selected == null || it.name in selected }
    /** The names a chat may select: visible to [identity] and, when [requested] is given, among the requested names. */
    fun selectable(identity: Identity, requested: List<String>?): Set<String> =
        visible(identity).map { it.name }.filter { requested == null || it in requested }.toSet()

    /** Prompt index for [identity]: what it may use and when to read it; no skill grants permissions. */
    // Compact on purpose: the index is rendered in every prompt; the full text comes from $NAME when a task matches.
    fun index(identity: Identity, selected: Set<String>? = null): String = available(identity, selected).takeIf { it.isNotEmpty() }
        ?.joinToString("\n", "Skills are guides, not tools. Call $NAME (name argument) before a task a guide covers; not for greetings, small talk or simple answers. " +
            "Skills never grant permissions.\n", if (omitted == 0) "" else "\n$omitted more skills not listed; use $NAME with an exact name if you know it.") {
            "- ${it.name}: ${briefly(it.description)}" } ?: ""

    /** First sentence, cut at a word boundary to at most [LIMIT] characters: the index is rendered in every prompt. */
    private fun briefly(description: String): String = description.substringBefore(". ").let { sentence ->
        if (sentence.length <= BRIEF_LIMIT) sentence else sentence.take(BRIEF_LIMIT).substringBeforeLast(' ') }

    /** Node-wide lookup for Administration. Model reads use the identity-scoped overload. */
    fun body(name: String): String = (find(name, all()) ?: onDemand(canonical(name), null) ?: throw UnknownSkill(name, all().map { it.name })).body
    /** A model read: the guide must be visible to [identity] and, when [selected] is given, selected for this chat. */
    fun body(identity: Identity, name: String, selected: Set<String>? = null): String {
        val visible = visible(identity)
        val skill = find(name, visible) ?: onDemand(canonical(name), identity) ?: throw UnknownSkill(name, visible.map { it.name })
        if (selected != null && skill.name !in selected) throw SkillNotSelected(skill.name)
        return skill.body
    }
    private fun find(name: String, available: List<Skill>): Skill? = available.find { it.name == name } ?: available.find { it.name == canonical(name) }
    /** A packaged guide the index announces but [LISTED] left out: loaded when asked for, with the user's own copy taking precedence. */
    private fun onDemand(name: String, identity: Identity?): Skill? {
        if (name !in indexNames) return null
        val copy = identity?.let { id -> try { overrides?.forOwner(id.userId)?.get(name) } catch (_: SkillRegistryInvalid) { null } }
        return copy ?: read("skills/$name.md")?.let { parse(name, it) }
    }

    companion object {
        const val NAME = "skills.read"
        const val RUN = "skills.run"
        private const val LIMIT = 40_000
        private const val BRIEF_LIMIT = 60
        /** Packaged skills loaded from the index; the index is rendered in every prompt, so the list stays short. */
        const val LISTED = 16
        val definition = ToolDefinition(NAME, "Skills", true, "Reads one of the node's skills; read-only, no side effects")
        val runDefinition = ToolDefinition(RUN, "Run skill", true, "Activates one listed skill for the current task; read-only, applies no permissions")
        val schema = ModelTool(NAME, "Read the full text of one skill listed in your instructions, only before a task it covers; never for greetings or simple answers.",
            "name", "Exact skill name from the list.")
        val runSchema = ModelTool(RUN, "Load one listed skill and mark it active for the current task, then apply its steps in this run. Same visibility and selection rules as skills.read; a skill grants no permissions.",
            "name", "Exact skill name from the list.", listOf("task" to "The current task this skill should guide, at most 2000 characters."), optional = setOf("task"))

        internal fun parse(name: String, text: String): Skill? {
            val match = Regex("\\A---\\n(.*?)\\n---\\n", RegexOption.DOT_MATCHES_ALL).find(text.replace("\r\n", "\n")) ?: return null
            val fields = match.groupValues[1].lines().mapNotNull { line -> line.split(':', limit = 2).takeIf { it.size == 2 }?.let { it[0].trim() to it[1].trim() } }.toMap()
            val description = fields["description"]?.take(300) ?: return null
            if (fields["name"] != name) return null
            return Skill(name, description, text.replace("\r\n", "\n").substring(match.range.last + 1).trim().take(LIMIT))
        }
        /** The text of a guide with [name], [description] and [content]: the same layout the packaged files use. */
        fun document(name: String, description: String, content: String): String = "---\nname: $name\ndescription: ${description.trim()}\n---\n${content.trim()}"
        /** The model may write a guide's name with other case, separators, a "skills/" prefix or ".md"; the name itself is still required. */
        internal fun canonical(name: String): String = name.trim().lowercase().removePrefix("skills/").removeSuffix(".md").replace(Regex("[\\s_]+"), "-")
        fun validate(arguments: Map<String, String>) {
            ArgumentRules.keys(arguments, setOf("name")); ArgumentRules.length("name", arguments.getValue("name"), 1..48, "Use a skill name exactly as listed.")
        }
        fun validateRun(arguments: Map<String, String>) {
            ArgumentRules.keys(arguments, setOf("name"), setOf("task")); ArgumentRules.length("name", arguments.getValue("name"), 1..48, "Use a skill name exactly as listed.")
            ArgumentRules.length("task", arguments["task"].orEmpty(), 0..2000, "Summarize the task in fewer characters.")
        }
    }
}
