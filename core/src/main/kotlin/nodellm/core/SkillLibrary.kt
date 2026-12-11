package nodellm.core

import com.google.gson.Gson
import com.google.gson.JsonObject
import java.io.File
import java.security.MessageDigest
import java.util.UUID

data class NodeSkill(val id: String, val name: String, val source: String, val content: String,
                     val enabled: Boolean, val sha256: String, val updatedAt: Long)

/** Master-managed prompt resources. Tool permission is always enforced independently of content. */
class SkillLibrary(private val directory: File) {
    private val gson = Gson()
    private val file = File(directory, "skills.json")
    /** Throws [SkillRegistryInvalid] for a damaged registry; its bytes are never rewritten by a read. */
    @Synchronized fun list(): List<NodeSkill> {
        if (!file.exists()) return emptyList()
        if (!file.isFile || file.length() > 65_536) throw SkillRegistryInvalid(REGISTRY)
        return SkillRegistryInvalid.entries(file.readBytes(), REGISTRY, 16, KEYS, entry = ::record).also { records ->
            if (records.map { it.id }.toSet().size != records.size || enabledSize(records) > 1536) throw SkillRegistryInvalid(REGISTRY)
        }
    }
    private fun record(value: JsonObject) = NodeSkill(SkillRegistryInvalid.string(value, "id", 36).also { require(UUID.fromString(it).toString() == it) },
        SkillRegistryInvalid.string(value, "name", 64).also { require(it.isNotBlank()) },
        SkillRegistryInvalid.string(value, "source", 256).also { require(it.isNotBlank()) },
        SkillRegistryInvalid.string(value, "content", 1536).also { require(it.isNotBlank()) },
        value.get("enabled").asJsonPrimitive.also { require(it.isBoolean) }.asBoolean,
        SkillRegistryInvalid.string(value, "sha256", 64), SkillRegistryInvalid.long(value, "updatedAt"))
        .also { require(it.sha256 == digest(it.content)) }
    private fun enabledSize(records: List<NodeSkill>) = records.filter { it.enabled }.sumOf { it.content.length + it.name.length + 8 }
    /** For writes: valid records are kept, invalid or over-budget ones dropped (logged without content) and the file is rewritten clean. */
    private fun salvage() = SkillRegistryInvalid.salvage(file, 65_536, REGISTRY, 16, KEYS,
        admit = { kept: List<NodeSkill>, it -> kept.none { k -> k.id == it.id } && enabledSize(kept + it) <= 1536 }, entry = ::record)
    @Synchronized fun save(id: String?, name: String, source: String, content: String, enabled: Boolean): NodeSkill {
        require(name.isNotBlank() && name.length <= 64 && source.isNotBlank() && source.length <= 256)
        require(content.isNotBlank() && content.length <= 1536)
        val salvaged = salvage(); val records = salvaged.kept.toMutableList()
        if (id != null) require(records.any { it.id == id }) { "Skill unavailable" }
        val result = NodeSkill(id ?: UUID.randomUUID().toString(), name, source, content, enabled, digest(content), System.currentTimeMillis())
        records.removeAll { it.id == result.id }; records.add(result)
        require(records.size <= 16 && records.filter { it.enabled }.sumOf { it.content.length + it.name.length + 8 } <= 1536) {
            "Enabled skills exceed 1536 characters: shorten the text or disable a skill"
        }
        write(records); return result
    }
    @Synchronized fun remove(id: String) {
        val salvaged = salvage(); if (salvaged.dropped > 0) write(salvaged.kept)
        require(salvaged.kept.any { it.id == id }) { "Skill unavailable" }
        write(salvaged.kept.filter { it.id != id })
    }
    /** Generation context: a damaged registry drops only these skills (the master sees the error in Administration). */
    @Synchronized fun context(): String = (try { list() } catch (_: SkillRegistryInvalid) { emptyList() }).filter { it.enabled }.takeIf { it.isNotEmpty() }?.joinToString("\n\n",
        "Available skills (master resources; they grant no tool permissions):\n") { "[${it.name}]\n${it.content}" } ?: ""
    private fun write(records: List<NodeSkill>) {
        check(directory.isDirectory || directory.mkdirs())
        val partial = File(directory, "skills.partial")
        val bytes = gson.toJson(records).toByteArray(); require(bytes.size <= 65536) { "Registry exceeds its storage limit" }
        AtomicWrite.write(file, bytes, "Could not save skills", partial)
    }
    private companion object { const val REGISTRY = "skills registry"
        val KEYS = setOf("id", "name", "source", "content", "enabled", "sha256", "updatedAt") }
    private fun digest(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
        .joinToString("") { "%02x".format(it.toInt() and 255) }
}
