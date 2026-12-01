package nodellm.android

import android.content.Context
import android.os.Build
import com.google.gson.Gson
import java.io.File
import java.util.zip.ZipFile

/**
 * Chooses the CPU backend variant once per process, before the first model load, using ggml's own
 * scoring of the installed `libggml-cpu-*` libraries. The report is shown only to the master.
 */
object CpuBackend {
    init { System.loadLibrary("nodellm") }
    private val pattern = Regex("libggml-cpu-[A-Za-z0-9_.]+\\.so")
    @Volatile var report: Map<String, Any?> = mapOf("variant" to null, "error" to "CPU backend is not initialized yet.")
        private set

    @Synchronized fun prepare(context: Context): Map<String, Any?> {
        if (report["variant"] != null) return report
        val libraries = libraries(context)
        report = try {
            @Suppress("UNCHECKED_CAST")
            (Gson().fromJson(nativeLoad(libraries.toTypedArray()), Map::class.java) as Map<String, Any?>) + ("installed" to libraries)
        } catch (error: Exception) {
            mapOf("variant" to null, "error" to (error.message ?: "CPU backend is not loaded."), "installed" to libraries)
        }
        return report
    }

    /** Variant libraries actually installed: inside the APK or its splits (default packaging), or extracted. */
    fun libraries(context: Context): List<String> {
        val info = context.applicationInfo
        val extracted = File(info.nativeLibraryDir ?: "").listFiles()?.map { it.name }?.filter(pattern::matches).orEmpty()
        val archives = listOfNotNull(info.sourceDir) + info.splitSourceDirs.orEmpty()
        val packaged = archives.flatMap { path ->
            ZipFile(path).use { zip ->
                val names = zip.entries().asSequence().map { it.name }.toList()
                val abi = Build.SUPPORTED_ABIS.firstOrNull { abi -> names.any { it.startsWith("lib/$abi/") } }
                names.filter { abi != null && it.startsWith("lib/$abi/") }.map { it.substringAfterLast('/') }.filter(pattern::matches)
            }
        }
        return (extracted + packaged).distinct().sorted()
    }

    private external fun nativeLoad(libraries: Array<String>): String
}
