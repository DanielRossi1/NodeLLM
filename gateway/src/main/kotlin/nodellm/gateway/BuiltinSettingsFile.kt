package nodellm.gateway

import com.google.gson.Gson
import nodellm.core.AtomicWrite
import java.io.File

/**
 * The master's settings for the built-in server, in builtin.json beside servers.json. A missing file means the defaults:
 * the server is enabled, no tool is off and no Android service is switched on. Writes are atomic; in memory when there is no directory.
 * Every write also keeps the same bytes in builtin.good. A damaged builtin.json reads as that last good copy; with none, it reads as
 * "server off" ([UNKNOWN]), because which tools the master had switched off is not known, and the master's next save replaces it.
 */
internal class BuiltinSettingsFile(private val directory: File?) {
    /**
     * [services] holds the wire names of the Android service bridges the owner switched on; absent means none.
     * [autoApprove] and [autoApproveTools] are the run-without-asking marks (see [McpAutoApproval]); absent means none.
     */
    data class Settings(val enabled: Boolean = true, val disabledTools: Set<String> = emptySet(), val services: Set<String> = emptySet(),
                        val autoApprove: Boolean = false, val autoApproveTools: Set<String> = emptySet())

    private val gson = Gson()
    private var memory = Settings()
    private val file get() = directory?.let { File(it, "builtin.json") }

    private val damage = StoredFileProblem("The built-in tool settings (builtin.json)")
    /** Why the file could not be read at the last read, or null: the admin page shows it. */
    val problem: String? get() = damage.current

    /**
     * A damaged file reads as the last good copy when there is one, and otherwise as [UNKNOWN]: the server off and no service or mark,
     * so damage never turns a tool or a switch back on.
     */
    fun read(): Settings {
        val target = file ?: return memory
        if (!target.exists()) { damage.clear(); return Settings() }
        return try { strict(target).also { damage.clear() } } catch (error: Exception) {
            val good = runCatching { strict(backup(target)) }.getOrNull()
            damage.report(target.name, error, if (good != null) "The node uses the last good copy until it is fixed or the settings are saved again"
                else "The built-in tools are switched off until the settings are saved again")
            good ?: UNKNOWN
        }
    }

    private fun backup(target: File) = File(target.parentFile, "builtin.good")

    private fun strict(target: File): Settings {
        val stored = gson.fromJson(target.readText(), Settings::class.java) ?: throw StoredFileUnreadable("it is empty")
        // Gson leaves a field a stored file lacks at its Java default, so the set is normalised here.
        return Settings(stored.enabled, stored.disabledTools ?: emptySet(), stored.services ?: emptySet(), stored.autoApprove, stored.autoApproveTools ?: emptySet())
    }

    fun write(settings: Settings) {
        val target = file ?: run { memory = settings; return }
        check(target.parentFile.isDirectory || target.parentFile.mkdirs())
        damage.preserve(fileRecordStore(target.absoluteFile.parentFile), target.name) { strict(target) }
        val bytes = gson.toJson(settings).toByteArray()
        AtomicWrite.write(target, bytes, "Could not save the built-in tool settings", File(target.parentFile, "builtin.partial"))
        AtomicWrite.write(backup(target), bytes, "Could not keep the last good built-in tool settings", File(target.parentFile, "builtin.good.partial"))
    }

    companion object {
        /** What a damaged file with no good copy reads as: the tool list and the switches are unknown, so the server stays off. */
        val UNKNOWN = Settings(enabled = false)
    }
}
