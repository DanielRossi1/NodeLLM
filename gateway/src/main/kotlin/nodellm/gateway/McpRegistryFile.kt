package nodellm.gateway

import nodellm.core.AtomicWrite
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.google.gson.reflect.TypeToken
import java.io.File

/** servers.json of the MCP directory, or memory when there is no directory. Writes are atomic; reads keep each stored flag. */
internal class McpRegistryFile(private val directory: File?) {
    private val gson = Gson(); private var memory = emptyList<McpServers.Server>()
    private val file get() = directory?.let { File(it, "servers.json") }
    private val damage = StoredFileProblem("The MCP server list (servers.json)")
    /** Why the file could not be read at the last read, or null: the admin page shows it. */
    val problem: String? get() = damage.current

    /**
     * Records written before a field existed read it as its default: reading never changes a stored enabled flag. A stored
     * trust setting is checked strictly first, so a damaged one stops the listing instead of quietly becoming the system setting.
     */
    fun read(): List<McpServers.Server> {
        val target = file ?: return memory
        if (!target.exists()) { damage.clear(); return emptyList() }
        return try { strict(target).also { damage.clear() } } catch (error: Exception) { damage.report(target.name, error); emptyList() }
    }

    private fun strict(target: File): List<McpServers.Server> = parse(target.readText())

    private fun parse(text: String): List<McpServers.Server> {
        val records = JsonParser.parseString(text).takeIf { it.isJsonArray }?.asJsonArray ?: throw StoredFileUnreadable("it is empty or is not a list of servers")
        records.forEach { record ->
            val data = record.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEach
            runCatching { TlsTrust.fromJson(data.get("tlsTrust")) }.exceptionOrNull()?.let { problem ->
                throw StoredFileUnreadable("MCP server ${data.get("name")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()} has an invalid certificate setting: ${problem.message}")
            }
        }
        return gson.fromJson<List<McpServers.Server>>(text, object : TypeToken<List<McpServers.Server>>() {}.type).map { s ->
            s.copy(disabledTools = s.disabledTools.orEmptyTools(), tlsTrust = s.tlsTrust.orSystem(), autoApproveTools = s.autoApproveTools.orEmptyTools())
        }
    }

    /** Gson leaves a field that a legacy record lacks null, whatever the Kotlin type says; a nullable receiver keeps the check. */
    private fun Set<String>?.orEmptyTools(): Set<String> = this ?: emptySet()
    private fun TlsTrust?.orSystem(): TlsTrust = this ?: TlsTrust.SYSTEM

    fun write(servers: List<McpServers.Server>) {
        val target = file ?: run { memory = servers; return }
        check(target.parentFile.isDirectory || target.parentFile.mkdirs())
        damage.preserve(fileRecordStore(target.absoluteFile.parentFile), target.name) { strict(target) }
        AtomicWrite.write(target, gson.toJson(servers).toByteArray(), "Could not save MCP servers", File(target.parentFile, "servers.partial"))
    }
}
