package nodellm.gateway

import nodellm.core.AtomicWrite
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.File

/** servers.json of the MCP directory, or memory when there is no directory. Writes are atomic; reads keep each stored flag. */
internal class McpRegistryFile(private val directory: File?) {
    private val gson = Gson(); private var memory = emptyList<McpServers.Server>()
    private val file get() = directory?.let { File(it, "servers.json") }

    /** Records written before a field existed read it as its default: reading never changes a stored enabled flag. */
    fun read(): List<McpServers.Server> = file?.takeIf { it.exists() }?.let {
        gson.fromJson<List<McpServers.Server>>(it.readText(), object : TypeToken<List<McpServers.Server>>() {}.type).map { s -> s.copy(disabledTools = s.disabledTools.orEmptyTools()) }
    } ?: if (file == null) memory else emptyList()

    /** Gson leaves a field that a legacy record lacks null, whatever the Kotlin type says; a nullable receiver keeps the check. */
    private fun Set<String>?.orEmptyTools(): Set<String> = this ?: emptySet()

    fun write(servers: List<McpServers.Server>) {
        val target = file ?: run { memory = servers; return }
        check(target.parentFile.isDirectory || target.parentFile.mkdirs())
        AtomicWrite.write(target, gson.toJson(servers).toByteArray(), "Could not save MCP servers", File(target.parentFile, "servers.partial"))
    }
}
