package nodellm.gateway

import nodellm.core.AtomicWrite
import nodellm.core.Identity
import nodellm.core.ModelTool
import nodellm.core.Role
import nodellm.core.SkillRegistryInvalid
import java.io.File

/**
 * Skills the model proposed and the master approved (create_skill). Read on demand like packaged ones; never permissions.
 * A master skill is shared by every conversation. A client's skill is private to that client, and can neither replace
 * nor shadow a shared or packaged skill (see [save]).
 */
class ModelSkills(private val directory: File?) {
    /** [owner] is null for shared (master) skills; registries written before owners existed load as shared. */
    data class Entry(val name: String, val description: String, val body: String, val createdAt: Long, val requestedBy: String,
                     val owner: String? = null)
    private val gson = com.google.gson.GsonBuilder().disableHtmlEscaping().create(); private val file get() = directory?.let { File(it, "model-skills.json") }
    private var memory = emptyList<Entry>()

    /** Every saved entry, for Administration. Throws [SkillRegistryInvalid] for a damaged registry; its bytes are never rewritten by a read. */
    @Synchronized fun list(): List<Entry> {
        val source = file ?: return memory
        if (!source.exists()) return emptyList()
        if (!source.isFile || source.length() > MAX_BYTES) throw SkillRegistryInvalid(REGISTRY)
        return SkillRegistryInvalid.entries(source.readBytes(), REGISTRY, TOTAL_LIMIT, KEYS, OPTIONAL, ::entry)
            .also { entries -> if (entries.map { it.owner to it.name }.toSet().size != entries.size) throw SkillRegistryInvalid(REGISTRY) }
    }
    private fun entry(value: com.google.gson.JsonObject): Entry {
        val owner = value.get("owner")?.takeUnless { it.isJsonNull }?.let { SkillRegistryInvalid.string(value, "owner", 256) }
        // Registries from before requestedBy was recorded load with the owner (or the master for shared skills) as the writer.
        val requestedBy = value.get("requestedBy")?.takeUnless { it.isJsonNull }?.let { SkillRegistryInvalid.string(value, "requestedBy", 256) }
            ?: owner ?: LEGACY_WRITER
        return Entry(SkillRegistryInvalid.string(value, "name", 48), SkillRegistryInvalid.string(value, "description", 300),
            SkillRegistryInvalid.string(value, "body", 16_384), SkillRegistryInvalid.long(value, "createdAt"), requestedBy, owner)
            .also { validate(it.name, it.description, it.body) }
    }
    /** For writes: valid entries are kept, invalid or duplicate ones dropped (logged without content); the file is rewritten clean. */
    private fun salvage(): List<Entry> {
        val source = file ?: return memory
        val salvaged = SkillRegistryInvalid.salvage(source, MAX_BYTES.toLong(), REGISTRY, TOTAL_LIMIT, KEYS, OPTIONAL,
            admit = { kept: List<Entry>, it -> kept.none { k -> k.owner == it.owner && k.name == it.name } }, entry = ::entry)
        if (salvaged.dropped > 0) write(salvaged.kept)
        return salvaged.kept
    }

    /** What [identity] may see: shared skills plus its own. A private skill named like a shared one stays hidden. */
    @Synchronized fun visible(identity: Identity): List<Entry> {
        val all = list()
        val shared = all.filter { it.owner == null }
        val names = shared.map { it.name }.toSet()
        return shared + all.filter { it.owner == identity.userId && it.name !in names }
    }

    /** A shared save replaces the shared skill of that name. A private save replaces only its owner's skill, and is refused
     *  when the name belongs to a packaged or shared skill. Entries are keyed by (owner, name), so another client's skill of the same
     *  name neither collides nor reveals itself: names are private per user. */
    @Synchronized fun save(entry: Entry, reserved: Set<String>): Boolean {
        validate(entry.name, entry.description, entry.body); require(entry.name !in reserved) { "A packaged skill already uses the name ${entry.name}; choose another name" }
        val current = salvage()
        val sameSlot = { saved: Entry -> saved.name == entry.name && saved.owner == entry.owner }
        val replaced = current.any(sameSlot)
        // Budgets are separate: client skills never use up the master's shared slots, and no client can take all the private room.
        if (entry.owner == null) {
            require(replaced || current.count { it.owner == null } < SHARED_LIMIT) { "The $SHARED_LIMIT shared-skill limit was reached; delete one in Administration first" }
        } else {
            // Only shared names are reserved (they are public, so refusing reveals nothing); other clients' names are invisible here.
            require(current.none { it.name == entry.name && it.owner == null }) { "A skill named ${entry.name} already exists; choose another name" }
            require(replaced || current.count { it.owner == entry.owner } < PRIVATE_LIMIT) { "Each user can keep $PRIVATE_LIMIT private skills; ask the master to delete one first" }
            require(replaced || current.count { it.owner != null } < PRIVATE_TOTAL) { "Clients can keep $PRIVATE_TOTAL private skills in all; ask the master to delete one first" }
        }
        // Byte budgets per class too: counts alone would let max-size bodies starve the shared 512 KiB registry.
        val projected = current.filterNot(sameSlot) + entry
        fun entryBytes(saved: Entry) = gson.toJson(saved).toByteArray().size
        if (entry.owner == null) {
            require(projected.filter { it.owner == null }.sumOf(::entryBytes) <= SHARED_BYTES) { "Shared skill space is full; delete a skill in Administration first" }
        } else {
            require(projected.filter { it.owner == entry.owner }.sumOf(::entryBytes) <= PRIVATE_OWNER_BYTES) { "Your private skill space is full; delete one first" }
            require(projected.filter { it.owner != null }.sumOf(::entryBytes) <= PRIVATE_TOTAL_BYTES) { "Client skill space is full; ask the master to delete one first" }
        }
        write(projected); return replaced
    }
    /** Removes only the entry named [name] that belongs to [owner] (null: the shared one). Other owners' entries are never touched. */
    @Synchronized fun remove(name: String, owner: String?): Boolean {
        val current = salvage(); val kept = current.filterNot { it.name == name && it.owner == owner }
        if (kept.size == current.size) return false
        write(kept); return true
    }
    /** Removes every skill of [owner] (the erase of a client's data); tolerates a damaged registry and cleans it. */
    @Synchronized fun purge(owner: String) {
        val current = salvage(); val kept = current.filterNot { it.owner == owner }
        if (kept.size != current.size) write(kept)
    }
    private fun write(entries: List<Entry>) {
        val target = file ?: run { memory = entries; return }
        check(target.parentFile.isDirectory || target.parentFile.mkdirs())
        val partial = File(target.parentFile, "model-skills.partial")
        // The serialized size is checked before the commit, so a valid save can never make the registry unreadable.
        val bytes = gson.toJson(entries).toByteArray(); require(bytes.size <= MAX_BYTES) { "Skill storage is full (512 KiB); delete a skill in Administration first" }
        AtomicWrite.write(target, bytes, "Could not save the skill", partial)
    }

    /** create_skill: the master approves each new or replaced skill; a master skill then appears in every chat, a client's only in its own. */
    inner class CreateTool(private val reserved: () -> Set<String>, private val clock: () -> Long = System::currentTimeMillis) : NodeTool {
        override val definition = ToolDefinition(CREATE, "Create skills", true, "Saves a reusable guide proposed by the model, after approval")
        override val schema = ModelTool(CREATE, "Save a reusable guide (skill) for a kind of task the user will repeat. Only when the user asks to " +
            "remember a procedure or create a skill. The master approves it; skills never grant permissions.", "name", "Short id: lowercase letters, digits, hyphens.",
            listOf("description" to "One sentence: what the skill does and when to use it.", "content" to "Step-by-step instructions in Markdown, at most 16 KB."))
        override val readOnly = false
        override fun validate(arguments: Map<String, String>) {
            ArgumentRules.keys(arguments, setOf("name", "description", "content"))
            validate(arguments.getValue("name"), arguments.getValue("description"), arguments.getValue("content"))
        }
        override fun execute(identity: Identity, arguments: Map<String, String>, cancelled: () -> Boolean): ToolExecution {
            validate(arguments)
            val name = arguments.getValue("name")
            // Only the master's skills are shared; a client's skill belongs to that client alone.
            val owner = identity.userId.takeUnless { identity.role == Role.MASTER }
            val replaced = save(Entry(name, arguments.getValue("description").trim(), arguments.getValue("content").trim(), clock(), identity.userId, owner), reserved())
            val scope = if (owner == null) "It is listed for every chat" else "It is listed only for your chats"
            return ToolExecution("${if (replaced) "Updated" else "Saved"} skill $name. $scope and can be read with skills.read.")
        }
    }

    companion object {
        const val CREATE = "skills.create"
        const val SHARED_LIMIT = 24; const val PRIVATE_LIMIT = 8; const val PRIVATE_TOTAL = 64
        /** Per-class byte budgets: together with JSON overhead they stay below the 512 KiB registry cap, so no class can starve the others. */
        const val SHARED_BYTES = 256 * 1024; const val PRIVATE_TOTAL_BYTES = 192 * 1024; const val PRIVATE_OWNER_BYTES = 64 * 1024
        private const val TOTAL_LIMIT = SHARED_LIMIT + PRIVATE_TOTAL; private const val REGISTRY = "model skills registry"
        private const val LEGACY_WRITER = "master"
        private val KEYS = setOf("name", "description", "body", "createdAt")
        private val OPTIONAL = setOf("owner", "requestedBy")
        const val MAX_BYTES = 512 * 1024
        /** Owner token used by Administration for shared (master) skills; user ids never equal it. */
        const val SHARED = "shared"
        fun ownerToken(owner: String?): String = owner ?: SHARED
        /** Inverse of [ownerToken]: null for shared; any other token names a user id and must be a single path segment. */
        fun ownerOf(token: String): String? = when {
            token == SHARED -> null
            token.isNotBlank() && token.length <= 256 && '/' !in token -> token
            else -> throw IllegalArgumentException("Unknown skill owner")
        }
        fun validate(name: String, description: String, body: String) {
            require(name.matches(Regex("[a-z][a-z0-9-]{1,47}"))) { "Use a short name of lowercase letters, digits and hyphens" }
            require(description.isNotBlank() && description.length <= 300 && description.none { it < ' ' }) { "Description: one line, at most 300 characters" }
            require(body.isNotBlank() && body.toByteArray().size <= 16_384 && '\u0000' !in body) { "Content: 1 byte to 16 KB of text" }
        }
    }
}
