package nodellm.gateway

import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import nodellm.core.SkillRegistryInvalid
import java.io.File

/**
 * Owner-keyed text records in one strict JSON file (atomic writes, fail-closed reads). Used for per-user skill
 * customizations and per-chat skill selections. A damaged file is preserved and reported; it never rewrites itself.
 */
class OwnedRecords(private val file: File?, private val registry: String, private val limits: Limits) {
    data class Limits(val total: Int, val perOwner: Int, val valueBytes: Int)
    data class Record(val owner: String, val key: String, val value: String, val updatedAt: Long)

    private val gson = GsonBuilder().disableHtmlEscaping().create()
    private var memory = emptyList<Record>()

    /** Every record, strictly validated. Throws [SkillRegistryInvalid] for a damaged file. */
    @Synchronized fun all(): List<Record> {
        val source = file ?: return memory
        if (!source.exists()) return emptyList()
        if (!source.isFile || source.length() > MAX_BYTES) throw SkillRegistryInvalid(registry)
        return SkillRegistryInvalid.entries(source.readBytes(), registry, limits.total, KEYS) { value ->
            Record(SkillRegistryInvalid.string(value, "owner", 256), SkillRegistryInvalid.string(value, "key", 256),
                SkillRegistryInvalid.string(value, "value", limits.valueBytes), SkillRegistryInvalid.long(value, "updatedAt"))
        }.also { records -> if (records.map { it.owner to it.key }.toSet().size != records.size) throw SkillRegistryInvalid(registry) }
    }
    fun forOwner(owner: String): List<Record> = all().filter { it.owner == owner }
    fun get(owner: String, key: String): Record? = all().find { it.owner == owner && it.key == key }

    /** Adds or replaces one owner's record; refuses values or counts beyond [limits] before anything is written. */
    @Synchronized fun put(owner: String, key: String, value: String, now: Long): Record {
        require(value.toByteArray().size <= limits.valueBytes) { "The saved text is too long" }
        val current = all()
        val record = Record(owner, key, value, now)
        val replacing = current.any { it.owner == owner && it.key == key }
        require(replacing || current.count { it.owner == owner } < limits.perOwner) { "The limit of ${limits.perOwner} saved items was reached; remove one first" }
        require(replacing || current.size < limits.total) { "The node has no room for another saved item" }
        write(current.filterNot { it.owner == owner && it.key == key } + record); return record
    }
    @Synchronized fun remove(owner: String, key: String): Boolean {
        val current = all(); val kept = current.filterNot { it.owner == owner && it.key == key }
        if (kept.size == current.size) return false
        write(kept); return true
    }

    /** Removes every record of [owner]: the erase of a client's data. */
    @Synchronized fun purge(owner: String) {
        val current = all(); val kept = current.filterNot { it.owner == owner }
        if (kept.size != current.size) write(kept)
    }

    private fun write(records: List<Record>) {
        val target = file ?: run { memory = records; return }
        check(target.parentFile.isDirectory || target.parentFile.mkdirs())
        val bytes = gson.toJson(records.map { r -> JsonObject().apply {
            addProperty("owner", r.owner); addProperty("key", r.key); addProperty("value", r.value); addProperty("updatedAt", r.updatedAt) } })
            .toByteArray()
        require(bytes.size <= MAX_BYTES) { "Saved skills storage is full; remove an item first" }
        val partial = File(target.parentFile, "${target.name}.partial")
        java.io.FileOutputStream(partial).use { it.write(bytes); it.fd.sync() }
        check(partial.renameTo(target)) { "Could not save" }
    }

    private companion object {
        val KEYS = setOf("owner", "key", "value", "updatedAt")
        const val MAX_BYTES = 4 * 1024 * 1024
    }
}
