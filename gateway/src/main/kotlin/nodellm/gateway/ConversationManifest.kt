package nodellm.gateway

import com.google.gson.Gson
import com.google.gson.JsonObject
import java.util.UUID
import nodellm.core.RecordStore

/** Retained IDs are the commit point. Uncommitted/retired records never become visible by namespace scan. */
internal data class ConversationIndex(val ids: List<String>, val pending: String? = null, val retired: String? = null)
internal class ConversationManifest(private val records: RecordStore, private val files: ConversationFiles) {
    /** An interrupted purge is completed before any index or namespace scan, so a removed run never reappears. */
    fun load(): ConversationIndex = if (records.exists(PURGE_INTENT)) completePurge(readIntent()) else readIndex(checkFiles = true)
    /** Commits the intent before any removal: a crash at any later point is finished by the next [load]. */
    fun purge(ids: Set<String>) {
        val value = JsonObject().apply { addProperty("version", 1); add("ids", Gson().toJsonTree(ids.map { ConversationManifest.canonical(it) }.sorted())) }
        files.write(records, PURGE_INTENT, value.toString().toByteArray())
        completePurge(ids)
    }
    fun write(index: ConversationIndex) {
        val value = JsonObject().apply {
            addProperty("version", 1); add("ids", Gson().toJsonTree(index.ids))
            addProperty("pending", index.pending); addProperty("retired", index.retired)
        }
        files.write(records, RETENTION_INDEX, value.toString().toByteArray())
    }
    fun recover(index: ConversationIndex): ConversationIndex {
        for (id in listOfNotNull(index.pending, index.retired)) {
            files.remove(records, "$id.json")
            files.remove(records, "$id.json.partial")
            // The pre-manifest writer used this temporary suffix; only transaction-owned IDs qualify.
            files.remove(records, "$id.partial")
        }
        if (index.pending == null && index.retired == null) return index
        return index.copy(pending = null, retired = null).also(::write)
    }
    /** Removes the records first, then the index entries, then the intent: every crash point leaves a state [load] completes. */
    private fun completePurge(ids: Set<String>): ConversationIndex {
        for (id in ids) listOf("json", "json.partial", "partial").forEach { files.remove(records, "$id.$it") }
        val base = readIndex(checkFiles = false)
        val next = ConversationIndex(base.ids.filter { it !in ids }, base.pending?.takeUnless { it in ids }, base.retired?.takeUnless { it in ids })
        write(next)
        files.remove(records, PURGE_INTENT)
        return next
    }
    private fun readIntent(): Set<String> {
        val bytes = readBounded(PURGE_INTENT, 16_384) { "Invalid conversation purge record" }
        val value = JsonInput.objectFrom(bytes, 16_384)
        require(value.keySet() == setOf("version", "ids") && value.get("version").toString() == "1") { "Unsupported conversation purge record" }
        val ids = value.getAsJsonArray("ids").map { canonical(it.asString) }
        require(ids.size <= 100 && ids.distinct().size == ids.size) { "Invalid conversation purge record" }
        return ids.toSet()
    }
    private fun readIndex(checkFiles: Boolean): ConversationIndex {
        if (!records.exists(RETENTION_INDEX)) {
            val entries = records.names() ?: error("Could not read conversation journal directory")
            val ids = entries.filter { it.substringAfterLast('.', "") == "json" }.sorted().map { canonical(it.substringBeforeLast('.', it)) }
            check(ids.size <= 100) { "Legacy conversation journal exceeds retention limit" }
            return ConversationIndex(ids)
        }
        val value = JsonInput.objectFrom(readBounded(RETENTION_INDEX, 16_384) { "Invalid conversation retention manifest" }, 16_384)
        require(value.keySet() == setOf("version", "ids", "pending", "retired")) { "Invalid retention manifest fields" }
        require(value.get("version").toString() == "1") { "Unsupported retention manifest" }
        val ids = value.getAsJsonArray("ids").map { canonical(it.asString) }
        require(ids.size <= 100 && ids.distinct().size == ids.size) { "Invalid retained conversation IDs" }
        fun optional(key: String) = value.get(key).takeUnless { it.isJsonNull }?.let { canonical(it.asString) }
        val pending = optional("pending"); val retired = optional("retired")
        require((pending == null || retired == null) && pending !in ids && retired !in ids)
        if (checkFiles) check(ids.all { records.exists("$it.json") }) { "Retained conversation snapshot is missing" }
        return ConversationIndex(ids, pending, retired)
    }
    /** Reads a control record only when it is present, regular and within [limit]; anything else is [invalid]. */
    private fun readBounded(name: String, limit: Int, invalid: () -> String): ByteArray {
        val length = records.length(name)
        check(length != null && length <= limit) { invalid() }
        return checkNotNull(records.read(name)) { invalid() }
    }
    companion object {
        private const val RETENTION_INDEX = "retention.index"
        private const val PURGE_INTENT = "purge.intent"
        fun canonical(id: String): String = id.also { require(UUID.fromString(it).toString() == it) { "Invalid conversation ID" } }
    }
}
