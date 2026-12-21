package nodellm.gateway

import com.google.gson.Gson
import com.google.gson.JsonObject
import java.security.MessageDigest
import nodellm.core.QueueFull
import nodellm.core.RecordNamespaces
import nodellm.core.RecordStore

/** Atomic owner snapshots and bounded transactional retention. Recovery never dispatches work. */
class ConversationStore internal constructor(private val root: RecordNamespaces?, private val files: ConversationFiles) {
    constructor(root: RecordNamespaces?) : this(root, ConversationFiles())
    private val memory = mutableMapOf<Pair<String, String>, JsonObject>()
    private val cache = mutableMapOf<Pair<String, String>, JsonObject>()
    private val gson = Gson()
    /** The owner's namespace: the lowercase hex SHA-256 of the user id, so no caller-supplied name reaches storage. */
    private fun namespace(user: String): String = MessageDigest.getInstance("SHA-256").digest(user.toByteArray())
        .joinToString("") { "%02x".format(it.toInt() and 255) }
    /** Null without a root (memory mode). The namespace may not exist yet; see [present]. */
    private fun records(user: String): RecordStore? = root?.open(namespace(user))
    private fun present(user: String): Boolean = root?.has(namespace(user)) == true
    /** Opens the owner's namespace for writing, creating it first. Null without a root. */
    private fun openCreating(user: String): RecordStore? {
        val namespaces = root ?: return null
        val name = namespace(user)
        check(namespaces.has(name) || namespaces.create(name)) { "Could not create the conversation journal" }
        return namespaces.open(name)
    }
    private fun bytes(id: String, data: Map<String, Any?>): ByteArray {
        ConversationManifest.canonical(id)
        require(data["id"] == id) { "Conversation snapshot ID mismatch" }
        return gson.toJson(data).toByteArray().also { check(it.size <= SnapshotBound.CAP_BYTES) { "Conversation journal exceeds 512 KiB" } }
    }
    /** Deletes every retained conversation run of one user. */
    @Synchronized fun purge(user: String) {
        root?.takeIf { it.has(namespace(user)) }?.let { check(it.delete(namespace(user))) }
        memory.keys.removeAll { it.first == user }; cache.keys.removeAll { it.first == user }
    }
    /** Removes the given runs of one user; an interrupted removal is completed by the next read of the journal. */
    @Synchronized fun purgeRuns(user: String, ids: Set<String>) {
        if (ids.isEmpty()) return
        val dir = records(user)
        if (dir == null) { ids.forEach { memory.remove(user to it); cache.remove(user to it) }; return }
        if (present(user)) { ConversationManifest(dir, files).purge(ids); ids.forEach { cache.remove(user to it) } }
    }
    /** Every retained run of every owner, as stored. A journal that cannot be read is skipped, so nothing is removed from it. */
    @Synchronized fun retainedRecords(): List<JsonObject> {
        val persisted = root?.let { namespaces -> namespaces.names().flatMap { retainedRecordsIn(namespaces.open(it)) } } ?: emptyList()
        return persisted + memory.values.map { it.deepCopy() }
    }
    private fun retainedRecordsIn(records: RecordStore): List<JsonObject> {
        val names = runCatching { ConversationManifest(records, files).load().ids.map { "$it.json" } }.getOrDefault(emptyList())
        return names.filter { records.length(it)?.let { size -> size <= 524_288 } == true }
            .mapNotNull { name -> runCatching { records.read(name)?.let { JsonInput.objectFrom(it, 524_288) } }.getOrNull() }
    }
    /** Updates only retained records: a late writer cannot resurrect an evicted conversation. */
    @Synchronized fun save(user: String, id: String, data: Map<String, Any?>) {
        val bytes = bytes(id, data)
        val dir = records(user)
        if (dir == null) {
            check(memory.containsKey(user to id)) { "Conversation is not retained" }
            memory[user to id] = JsonInput.objectFrom(bytes, 524_288); return
        }
        check(present(user) && id in ConversationManifest(dir, files).load().ids) { "Conversation is not retained" }
        files.write(dir, "$id.json", bytes)
        cache[user to id] = JsonInput.objectFrom(bytes, 524_288)
    }
    /** Persist before dispatch; keep every previous snapshot until the manifest commits the replacement. */
    @Synchronized fun admit(user: String, id: String, data: Map<String, Any?>, activeIds: Set<String>) {
        val bytes = bytes(id, data)
        val dir = openCreating(user)
        val manifest = dir?.let { ConversationManifest(it, files) }
        val index = manifest?.let { it.recover(it.load()) }
        var ids = index?.ids ?: memory.keys.filter { it.first == user }.map { it.second }
        // A full journal is checked first: a missing or damaged snapshot is quarantined so it cannot block every new run.
        if (manifest != null && ids.size >= RETAINED_LIMIT) { list(user); ids = manifest.load().ids }
        require(id !in ids) { "Conversation already retained" }
        val oldest = if (ids.size < RETAINED_LIMIT) null else list(user).lastOrNull {
            it.get("id").asString !in activeIds && it.get("state").asString in ConversationRun.terminalStates
        }?.get("id")?.asString ?: throw QueueFull("Conversation journal limit reached")
        if (dir == null) {
            val snapshot = JsonInput.objectFrom(bytes, 524_288)
            memory[user to id] = snapshot
            oldest?.let { memory.remove(user to it) }; return
        }
        check(!dir.exists("$id.json") && !dir.exists("$id.json.partial")) { "Conversation path already exists" }
        val before = ConversationIndex(ids, pending = id)
        try {
            manifest!!.write(before)
            files.write(dir, "$id.json", bytes)
            manifest.write(ConversationIndex(ids.filter { it != oldest } + id, retired = oldest))
        } catch (failure: Exception) {
            // A rename may have succeeded despite a reported failure: observe the actual commit before deciding.
            val current = runCatching { manifest!!.load() }.getOrElse { failure.addSuppressed(it); throw failure }
            if (id !in current.ids) {
                runCatching { manifest!!.recover(current) }.exceptionOrNull()?.let(failure::addSuppressed)
                throw failure
            }
        }
        // A committed admission remains successful. Failed housekeeping stays bounded and blocks the next admission.
        try { manifest!!.recover(manifest.load()) } catch (_: Exception) { /* Manifest retains deferred cleanup. */ }
        cache[user to id] = JsonInput.objectFrom(bytes, 524_288); oldest?.let { cache.remove(user to it) }
    }
    @Synchronized fun read(user: String, id: String): JsonObject? {
        ConversationManifest.canonical(id)
        val dir = records(user)
        if (dir != null && (!present(user) || id !in ConversationManifest(dir, files).load().ids)) return null
        return snapshot(user, id, dir)
    }
    private fun snapshot(user: String, id: String, dir: RecordStore?): JsonObject? {
        val raw = (if (dir == null) memory[user to id] else cache[user to id] ?: run {
            val name = "$id.json"
            val size = dir.length(name)
            check(size != null && size <= 524_288) { "Conversation journal is missing or too large" }
            JsonInput.objectFrom(checkNotNull(dir.read(name)) { "Conversation journal is missing" }, 524_288).also { cache[user to id] = it }
        }) ?: return null
        val value = raw.deepCopy()
        require(value.get("id").asString == id) { "Conversation journal ID mismatch" }
        if (value.get("state").asString !in ConversationRun.terminalStates) {
            value.addProperty("state", "INTERRUPTED")
            val waiting = value.get("waitingForModel")?.takeIf { it.isJsonPrimitive }?.asBoolean == true
            value.addProperty("error", if (waiting) "The service restarted before a model was loaded. Send the message again." else "The service restarted. Tools were not run again.")
        }
        return value
    }
    /** The owner's retained runs, newest first. A run whose journal is missing or damaged is skipped and quarantined, so one bad file never hides the others. */
    @Synchronized fun list(user: String): List<JsonObject> {
        val dir = records(user)
        val manifest = dir?.takeIf { present(user) }?.let { ConversationManifest(it, files) }
        val ids = if (dir == null) memory.keys.filter { it.first == user }.map { it.second } else manifest?.load()?.ids ?: emptyList()
        val damaged = mutableListOf<String>()
        val runs = ids.mapNotNull { id -> try { snapshot(user, id, dir) } catch (failure: Exception) { damaged += id; null } }
        if (manifest != null && damaged.isNotEmpty()) quarantine(user, dir, manifest, damaged)
        return runs.map { it.apply { remove("transcript"); remove("events"); remove("reasoning"); remove("typedUrls"); remove("facts") } }
            .sortedByDescending { it.get("createdAt").asLong }
    }
    /** Keeps a copy of each unreadable journal as `<id>.json.damaged`, then drops it from the index through the crash-safe purge. */
    private fun quarantine(user: String, dir: RecordStore, manifest: ConversationManifest, ids: List<String>) {
        for (id in ids) {
            cache.remove(user to id)
            val name = "$id.json"
            val kept = runCatching { dir.length(name)?.takeIf { it <= EVIDENCE_LIMIT }?.let { dir.read(name) }?.also { files.write(dir, "$name.damaged", it) } }.getOrNull() != null
            System.err.println("NodeLLM conversation journal ${id.take(8)} is " + (if (dir.exists(name)) "damaged" else "missing") +
                "; skipped" + if (kept) " and kept as $name.damaged" else "")
        }
        runCatching { manifest.purge(ids.toSet()) }.onFailure { System.err.println("NodeLLM could not drop damaged conversation journals: ${it.message}") }
    }
    private companion object {
        const val RETAINED_LIMIT = 100
        const val EVIDENCE_LIMIT = 8L * 1024 * 1024
    }
}
