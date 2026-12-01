package nodellm.android

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.Debug
import java.io.File

/** Device sensors and counters read by the benchmark. Unreadable sensors are reported as null, never guessed. */
object BenchEnv {
    fun hardware(): Map<String, Any?> = mapOf(
        "model" to Build.MODEL, "release" to Build.VERSION.RELEASE, "sdk" to Build.VERSION.SDK_INT,
        "abis" to Build.SUPPORTED_ABIS.toList(), "cpus" to cpus(), "memTotalKb" to meminfo("MemTotal"))

    /** Per core: max frequency (kHz), governor, online flag, as exposed by the kernel. */
    private fun cpus(): List<Map<String, Any?>> = File("/sys/devices/system/cpu").listFiles()
        .orEmpty().filter { Regex("cpu\\d+").matches(it.name) }.sortedBy { it.name.removePrefix("cpu").toInt() }
        .map { cpu -> mapOf("cpu" to cpu.name,
            "maxKHz" to read(File(cpu, "cpufreq/cpuinfo_max_freq"))?.toLongOrNull(),
            "governor" to read(File(cpu, "cpufreq/scaling_governor")),
            "online" to (read(File(cpu, "online")) ?: "1")) }

    /** Clears the peak RSS (VmHWM) of this process; false when the kernel or SELinux refuses it. */
    fun resetPeak(): Boolean = runCatching { File("/proc/self/clear_refs").writeText("5"); true }.getOrDefault(false)

    /** Cumulative major page faults of this process (/proc/self/stat field 12); -1 when unreadable. */
    fun majorFaults(): Long = runCatching {
        File("/proc/self/stat").readText().substringAfterLast(')').trim().split(' ')[9].toLong()
    }.getOrDefault(-1L)

    fun memory(): Map<String, Any?> {
        val status = File("/proc/self/status").readLines().associate { line ->
            line.substringBefore(':') to line.substringAfter(':').trim().substringBefore(' ').toLongOrNull() }
        val pss = runCatching { File("/proc/self/smaps_rollup").readLines().firstOrNull { it.startsWith("Pss:") }
            ?.substringAfter(':')?.trim()?.substringBefore(' ')?.toLong() }.getOrNull()
        return mapOf("vmHwmKb" to status["VmHWM"], "vmRssKb" to status["VmRSS"], "rssAnonKb" to status["RssAnon"], "pssKb" to pss,
            "rssFileKb" to status["RssFile"], "nativeHeapKb" to Debug.getNativeHeapAllocatedSize() / 1024,
            "memAvailableKb" to meminfo("MemAvailable"))
    }

    /** Battery temperature in degrees Celsius from the sticky broadcast (no permission needed). */
    fun batteryC(context: Context): Double? {
        val tenths = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) ?: -1
        return if (tenths >= 0) tenths / 10.0 else null
    }

    /** Hottest thermal zone whose type starts with "cpu"; null when no such zone is readable. */
    fun cpuThermalC(): Double? {
        val zones = File("/sys/class/thermal").listFiles().orEmpty().filter { it.name.startsWith("thermal_zone") }
        val cpu = zones.filter { read(File(it, "type"))?.startsWith("cpu") == true }
        return cpu.mapNotNull { read(File(it, "temp"))?.toLongOrNull() }.maxOrNull()?.let { it / 1000.0 }
    }

    /** Publishes files/bench/<name>.json atomically (write to .partial, then rename). */
    fun writeReport(context: Context, report: Map<String, Any?>, name: String) {
        val directory = File(context.filesDir, "bench").apply { mkdirs() }
        val temporary = File(directory, "$name.json.partial")
        temporary.writeText(com.google.gson.GsonBuilder().setPrettyPrinting().serializeNulls().create().toJson(report))
        check(temporary.renameTo(File(directory, "$name.json"))) { "Could not publish the benchmark report" }
    }

    private fun meminfo(key: String): Long? = File("/proc/meminfo").takeIf { it.canRead() }?.readLines()
        ?.firstOrNull { it.startsWith("$key:") }?.substringAfter(':')?.trim()?.substringBefore(' ')?.toLongOrNull()

    private fun read(file: File): String? = runCatching { file.readText().trim() }.getOrNull()
}
