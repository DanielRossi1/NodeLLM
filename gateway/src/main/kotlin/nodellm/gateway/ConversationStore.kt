package nodellm.gateway

import com.google.gson.Gson
import com.google.gson.JsonObject
import java.io.File
import java.security.MessageDigest
import nodellm.core.QueueFull

/** Atomic owner snapshots and bounded transactional retention. Recovery never dispatches work. */
class ConversationStore internal constructor(private val root: File?, private val files: ConversationFiles) {
    constructor(root: File? = null) : this(root, ConversationFiles())
    private val memory = mutableMapOf<Pair<String, String>, JsonObject>()
    private val cache = mutableMapOf<Pair<String, String>, JsonObject>()
    private val gson = Gson()
    private fun directory(user: String) = root?.resolve(MessageDigest.getInstance("SHA-256").digest(user.toByteArray())
        .joinToString("") { "%02x".format(it.toInt() and 255) })
    private fun bytes(id: String, data: Map<String, Any?>): ByteArray {
        ConversationManifest.canonical(id)
        require(data["id"] == id) { "Conversation snapshot ID mismatch" }
        return gson.toJson(data).toByteArray().also { check(it.size <= SnapshotBound.CAP_BYTES) { "Conversation journal exceeds 512 KiB" } }
    }
    /** Deletes every retained conversation run of one user. */
    @Synchronized fun purge(user: String) { directory(user)?.takeIf { it.exists() }?.let { check(it.deleteRecursively()) }; memory.keys.removeAll { it.first == user }; cache.keys.removeAll { it.first == user } }
    /** Removes the given runs of one user; an interrupted removal is completed by the next read of the journal. */
    @Synchronized fun purgeRuns(user: String, ids: Set<String>) {
        if (ids.isEmpty()) return
        val dir = directory(user)
        if (dir == null) { ids.forEach { memory.remove(user to it); cache.remove(user to it) }; return }
        if (dir.isDirectory) { ConversationManifest(dir, files).purge(ids); ids.forEach { cache.remove(user to it) } }
    }
    /** Every retained run of every owner, as stored. A journal that cannot be read is skipped, so nothing is removed from it. */
    @Synchronized fun retainedRecords(): List<JsonObject> {
        val journals = root?.listFiles()?.filter { it.isDirectory } ?: emptyList()
        val stored = journals.flatMap { dir -> runCatching { ConversationManifest(dir, files).load().ids.map { dir.resolve("$it.json") } }.getOrDefault(emptyList()) }
            .filter { it.isFile && it.length() <= 524_288 }.mapNotNull { runCatching { JsonInput.objectFrom(it.readBytes(), 524_288) }.getOrNull() }
        return stored + memory.values.map { it.deepCopy() }
    }
    /** Updates only retained records: a late writer cannot resurrect an evicted conversation. */
    @Synchronized fun save(user: String, id: String, data: Map<String, Any?>) {
        val bytes = bytes(id, data)
        val dir = directory(user)
        if (dir == null) {
            check(memory.containsKey(user to id)) { "Conversation is not retained" }
            memory[user to id] = JsonInput.objectFrom(bytes, 524_288); return
        }
        check(dir.isDirectory && id in ConversationManifest(dir, files).load().ids) { "Conversation is not retained" }
        files.write(dir.resolve("$id.json"), bytes)
        cache[user to id] = JsonInput.objectFrom(bytes, 524_288)
    }
    /** Persist before dispatch; keep every previous snapshot until the manifest commits the replacement. */
    @Synchronized fun admit(user: String, id: String, data: Map<String, Any?>, activeIds: Set<String>) {
        val bytes = bytes(id, data)
        val dir = directory(user)
        if (dir != null) check(dir.isDirectory || dir.mkdirs()) { "Could not create the conversation journal" }
        val manifest = dir?.let { ConversationManifest(it, files) }
        val index = manifest?.let { it.recover(it.load()) }
        val ids = index?.ids ?: memory.keys.filter { it.first == user }.map { it.second }
        require(id !in ids) { "Conversation already retained" }
        val oldest = if (ids.size < 100) null else list(user).lastOrNull {
            it.get("id").asString !in activeIds && it.get("state").asString in ConversationRun.terminalStates
        }?.get("id")?.asString ?: throw QueueFull("Conversation journal limit reached")
        if (dir == null) {
            val snapshot = JsonInput.objectFrom(bytes, 524_288)
            memory[user to id] = snapshot
            oldest?.let { memory.remove(user to it) }; return
        }
        check(!dir.resolve("$id.json").exists() && !dir.resolve("$id.json.partial").exists()) { "Conversation path already exists" }
        val before = ConversationIndex(ids, pending = id)
        try {
            manifest!!.write(before)
            files.write(dir.resolve("$id.json"), bytes)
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
        val dir = directory(user)
        if (dir != null && (!dir.exists() || id !in ConversationManifest(dir, files).load().ids)) return null
        return snapshot(user, id, dir)
    }
    private fun snapshot(user: String, id: String, dir: File?): JsonObject? {
        val raw = (if (dir == null) memory[user to id] else cache[user to id] ?: run {
            val file = dir.resolve("$id.json")
            check(file.isFile && file.length() <= 524_288) { "Conversation journal is missing or too large" }
            JsonInput.objectFrom(file.readBytes(), 524_288).also { cache[user to id] = it }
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
    @Synchronized fun list(user: String): List<JsonObject> {
        val dir = directory(user)
        val ids = if (dir == null) memory.keys.filter { it.first == user }.map { it.second }
            else if (!dir.exists()) emptyList() else ConversationManifest(dir, files).load().ids
        return ids.mapNotNull { snapshot(user, it, dir)?.apply { remove("transcript"); remove("events"); remove("reasoning"); remove("typedUrls"); remove("facts") } }
            .sortedByDescending { it.get("createdAt").asLong }
    }
}
