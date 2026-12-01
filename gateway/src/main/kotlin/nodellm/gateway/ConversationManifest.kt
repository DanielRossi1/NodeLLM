package nodellm.gateway

import com.google.gson.Gson
import com.google.gson.JsonObject
import java.io.File
import java.util.UUID

/** Retained IDs are the commit point. Uncommitted/retired files never become visible by directory scan. */
internal data class ConversationIndex(val ids: List<String>, val pending: String? = null, val retired: String? = null)
internal class ConversationManifest(private val directory: File, private val files: ConversationFiles) {
    private val manifest = directory.resolve("retention.index")
    private val purgeIntent = directory.resolve("purge.intent")
    /** An interrupted purge is completed before any index or directory scan, so a removed run never reappears. */
    fun load(): ConversationIndex = if (purgeIntent.exists()) completePurge(readIntent()) else readIndex(checkFiles = true)
    /** Commits the intent before any removal: a crash at any later point is finished by the next [load]. */
    fun purge(ids: Set<String>) {
        val value = JsonObject().apply { addProperty("version", 1); add("ids", Gson().toJsonTree(ids.map { ConversationManifest.canonical(it) }.sorted())) }
        files.write(purgeIntent, value.toString().toByteArray())
        completePurge(ids)
    }
    fun write(index: ConversationIndex) {
        val value = JsonObject().apply {
            addProperty("version", 1); add("ids", Gson().toJsonTree(index.ids))
            addProperty("pending", index.pending); addProperty("retired", index.retired)
        }
        files.write(manifest, value.toString().toByteArray())
    }
    fun recover(index: ConversationIndex): ConversationIndex {
        for (id in listOfNotNull(index.pending, index.retired)) {
            files.remove(directory.resolve("$id.json"))
            files.remove(directory.resolve("$id.json.partial"))
            // The pre-manifest writer used this temporary suffix; only transaction-owned IDs qualify.
            files.remove(directory.resolve("$id.partial"))
        }
        if (index.pending == null && index.retired == null) return index
        return index.copy(pending = null, retired = null).also(::write)
    }
    /** Removes the files first, then the index entries, then the intent: every crash point leaves a state [load] completes. */
    private fun completePurge(ids: Set<String>): ConversationIndex {
        for (id in ids) listOf("json", "json.partial", "partial").forEach { files.remove(directory.resolve("$id.$it")) }
        val base = readIndex(checkFiles = false)
        val next = ConversationIndex(base.ids.filter { it !in ids }, base.pending?.takeUnless { it in ids }, base.retired?.takeUnless { it in ids })
        write(next)
        files.remove(purgeIntent)
        return next
    }
    private fun readIntent(): Set<String> {
        check(purgeIntent.isFile && purgeIntent.length() <= 16_384) { "Invalid conversation purge record" }
        val value = JsonInput.objectFrom(purgeIntent.readBytes(), 16_384)
        require(value.keySet() == setOf("version", "ids") && value.get("version").toString() == "1") { "Unsupported conversation purge record" }
        val ids = value.getAsJsonArray("ids").map { canonical(it.asString) }
        require(ids.size <= 100 && ids.distinct().size == ids.size) { "Invalid conversation purge record" }
        return ids.toSet()
    }
    private fun readIndex(checkFiles: Boolean): ConversationIndex {
        if (!manifest.exists()) {
            val entries = directory.listFiles() ?: error("Could not read conversation journal directory")
            val ids = entries.filter { it.extension == "json" }.map { canonical(it.nameWithoutExtension) }
            check(ids.size <= 100) { "Legacy conversation journal exceeds retention limit" }
            return ConversationIndex(ids)
        }
        check(manifest.isFile && manifest.length() <= 16_384) { "Invalid conversation retention manifest" }
        val value = JsonInput.objectFrom(manifest.readBytes(), 16_384)
        require(value.keySet() == setOf("version", "ids", "pending", "retired")) { "Invalid retention manifest fields" }
        require(value.get("version").toString() == "1") { "Unsupported retention manifest" }
        val ids = value.getAsJsonArray("ids").map { canonical(it.asString) }
        require(ids.size <= 100 && ids.distinct().size == ids.size) { "Invalid retained conversation IDs" }
        fun optional(key: String) = value.get(key).takeUnless { it.isJsonNull }?.let { canonical(it.asString) }
        val pending = optional("pending"); val retired = optional("retired")
        require((pending == null || retired == null) && pending !in ids && retired !in ids)
        if (checkFiles) check(ids.all { directory.resolve("$it.json").isFile }) { "Retained conversation snapshot is missing" }
        return ConversationIndex(ids, pending, retired)
    }
    companion object {
        fun canonical(id: String): String = id.also { require(UUID.fromString(it).toString() == it) { "Invalid conversation ID" } }
    }
}
