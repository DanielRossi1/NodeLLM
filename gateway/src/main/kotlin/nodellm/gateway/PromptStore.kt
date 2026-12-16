package nodellm.gateway

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.util.UUID
import nodellm.core.RecordStore

/** The preset changed after the client read it: the request would not get the parameters it showed. */
class PresetChanged : IllegalStateException("The preset has changed: reload it before sending.")

/** Personal prompt library: one atomically replaced record per identity, never shared between users. */
class PromptStore internal constructor(private val records: RecordStore?) {
    private val memory = mutableMapOf<String, JsonArray>()
    private val gson = Gson()
    companion object { const val ITEMS = 100; const val BYTES = 262_144 }

    private fun read(user: String): JsonArray {
        val store = records ?: return memory[user]?.deepCopy() ?: JsonArray()
        val name = ownerRecordName(user)
        val size = store.length(name) ?: return JsonArray()
        check(size <= BYTES) { "Prompt library exceeds its limit" }
        val bytes = checkNotNull(store.read(name)) { "Prompt library is missing" }
        return gson.fromJson(String(bytes, Charsets.UTF_8), JsonArray::class.java)
    }
    private fun write(user: String, items: JsonArray) {
        val bytes = items.toString().toByteArray()
        require(bytes.size <= BYTES) { "The prompt library exceeds ${BYTES / 1024} KiB." }
        val store = records ?: run { memory[user] = items.deepCopy(); return }
        check(store.create()) { "Could not create the prompt library." }
        store.writeAtomic(ownerRecordName(user), bytes, "Could not save the prompt library.")
    }

    @Synchronized fun list(user: String): List<JsonObject> = read(user).map { it.asJsonObject }.sortedByDescending { it["updatedAt"].asLong }
    @Synchronized fun get(user: String, id: String): JsonObject? = runCatching { UUID.fromString(id) }.getOrNull()
        ?.let { read(user).map { it.asJsonObject }.firstOrNull { item -> item["id"].asString == id } }

    /** Creates when [id] is null, otherwise replaces title, text and parameters of an owned item. */
    @Synchronized fun save(user: String, id: String?, title: String, text: String, parameters: JsonObject?): JsonObject {
        require(title.isNotBlank() && title.length <= 80 && text.isNotBlank() && text.length <= 8000 && '\u0000' !in title + text)
        parameters?.let { require(!it.has("rollingContext")); SamplingJson.parse(it, effort = true) }
        val items = read(user)
        val now = System.currentTimeMillis()
        val existing = id?.let { value -> items.map { it.asJsonObject }.firstOrNull { it["id"].asString == value } ?: throw NoSuchElementException() }
        if (existing == null) check(items.size() < ITEMS) { "You already have $ITEMS saved prompts: delete some first." }
        val item = JsonObject().apply {
            addProperty("id", existing?.get("id")?.asString ?: UUID.randomUUID().toString()); addProperty("title", title.trim()); addProperty("text", text)
            parameters?.let { add("parameters", it.deepCopy()) }
            addProperty("createdAt", existing?.get("createdAt")?.asLong ?: now); addProperty("updatedAt", now)
            addProperty("version", (existing?.get("version")?.asLong ?: if (existing == null) 0 else 1) + 1)
        }
        val next = JsonArray().apply { items.filter { it.asJsonObject["id"].asString != item["id"].asString }.forEach(::add); add(item) }
        write(user, next)
        return item
    }

    @Synchronized fun purge(user: String) {
        records?.let { store -> val name = ownerRecordName(user); check(!store.exists(name) || store.delete(name)) }
        memory.remove(user)
    }

    @Synchronized fun delete(user: String, id: String): Boolean {
        val items = read(user)
        val next = JsonArray().apply { items.filter { it.asJsonObject["id"].asString != id }.forEach(::add) }
        if (next.size() == items.size()) return false
        write(user, next); return true
    }

    /** Applies `"preset": id` (and optional `"presetVersion"`) to a job body: stored parameters are defaults, explicit ones win. */
    fun applyPreset(user: String, body: ByteArray): ByteArray {
        val data = runCatching { JsonInput.objectFrom(body) }.getOrNull() ?: return body
        val id = data.remove("preset") ?: return body
        require(id.isJsonPrimitive && id.asJsonPrimitive.isString) { "Invalid preset." }
        val stored = get(user, id.asString) ?: throw IllegalArgumentException("Preset not found.")
        // Optional precondition: the client pins the version it displayed (records without it are version 1).
        data.remove("presetVersion")?.let { pinned ->
            require(pinned.isJsonPrimitive && pinned.asJsonPrimitive.isNumber) { "Invalid preset version." }
            val version = runCatching { pinned.asBigDecimal.longValueExact() }.getOrNull()
            require(version != null && version in 1..9_007_199_254_740_991L) { "Invalid preset version." }
            if (version != (stored["version"]?.asLong ?: 1)) throw PresetChanged()
        }
        val explicit = data.get("parameters")?.also { require(it.isJsonObject) { "Invalid request parameters." } }?.asJsonObject
        val merged = stored["parameters"]?.asJsonObject?.deepCopy() ?: JsonObject()
        explicit?.entrySet()?.forEach { (key, value) -> merged.add(key, value) }
        if (merged.size() > 0) data.add("parameters", merged)
        return data.toString().toByteArray()
    }
}
