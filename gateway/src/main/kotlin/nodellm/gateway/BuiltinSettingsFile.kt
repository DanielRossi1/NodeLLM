package nodellm.gateway

import com.google.gson.Gson
import nodellm.core.AtomicWrite
import java.io.File

/**
 * The master's settings for the built-in server, in builtin.json beside servers.json. A missing file means the defaults:
 * the server is enabled, no tool is off and no Android service is switched on. Writes are atomic; in memory when there is no directory.
 */
internal class BuiltinSettingsFile(private val directory: File?) {
    /** [services] holds the wire names of the Android service bridges the owner switched on; absent means none. */
    data class Settings(val enabled: Boolean = true, val disabledTools: Set<String> = emptySet(), val services: Set<String> = emptySet())

    private val gson = Gson()
    private var memory = Settings()
    private val file get() = directory?.let { File(it, "builtin.json") }

    fun read(): Settings {
        val target = file ?: return memory
        if (!target.exists()) return Settings()
        val stored = gson.fromJson(target.readText(), Settings::class.java)
        // Gson leaves a field a stored file lacks at its Java default, so the set is normalised here.
        return Settings(stored.enabled, stored.disabledTools ?: emptySet(), stored.services ?: emptySet())
    }

    fun write(settings: Settings) {
        val target = file ?: run { memory = settings; return }
        check(target.parentFile.isDirectory || target.parentFile.mkdirs())
        AtomicWrite.write(target, gson.toJson(settings).toByteArray(), "Could not save the built-in tool settings", File(target.parentFile, "builtin.partial"))
    }
}
