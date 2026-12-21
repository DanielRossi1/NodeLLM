package nodellm.android

import android.app.ActivityManager
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import nodellm.core.SnapshotFields
import java.io.File

/** Read-only process/device measurements. Each field degrades alone; CPU is normalized to all reported logical CPUs. */
class NodeDiagnostics(private val node: NodeRuntime) {
    private val temperatures = NodeTemperatures(node.context)
    private val cpuReadings = CpuReadings()
    private val started = SystemClock.elapsedRealtime()
    private var previousWall = started
    private var previousCpu = Process.getElapsedCpuTime()
    private var cachedAt = 0L
    private var cached: Map<String, Any> = emptyMap()

    @Synchronized
    fun snapshot(): Map<String, Any> {
        val now = SystemClock.elapsedRealtime()
        if (cached.isNotEmpty() && now - cachedAt < 1000) return cached
        val failures = mutableListOf<String>()
        fun <T> field(name: String, fallback: T, block: () -> T): T = SnapshotFields.read(failures, name, fallback, block)
        val memory = field("memory", ActivityManager.MemoryInfo()) { ActivityManager.MemoryInfo().also { node.context.getSystemService(ActivityManager::class.java).getMemoryInfo(it) } }
        val cpus = Runtime.getRuntime().availableProcessors()
        val cpu = Process.getElapsedCpuTime()
        val window = now - previousWall
        val process = field("proc", emptyMap<String, String>()) { File("/proc/self/status").readLines().associate { it.substringBefore(':') to it.substringAfter(':').trim() } }
        fun bytes(key: String): Long = (process[key]?.substringBefore(' ')?.toLongOrNull() ?: -1L).let { if (it < 0) -1 else it * 1024 }
        val battery = field("battery", null as Intent?) { node.context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) }
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val batteryTenths = battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1000)?.takeIf { it != -1000 }
        val values = linkedMapOf<String, Any?>(
            "platform" to "android", "status" to node.status, "urls" to field("urls", emptyList<String>()) { node.urls() },
            "uptimeMs" to now - started, "serverListening" to (node.server != null),
            "runtime" to runtimeLabel(), "inferenceDevice" to node.backend.loadedDevice.name, "cpuBackend" to CpuBackend.report,
            "model" to (node.backend.models.firstOrNull()?.id ?: "No model"), "runtimeReady" to node.backend.models.isNotEmpty(), "logicalCpus" to cpus,
            "cpuCores" to field("cpuCores", emptyList<Map<String, Any?>>()) { cpuReadings.snapshot() },
            "cpuTopology" to field("cpuTopology", null as Map<String, Any?>?) { nodellm.core.CpuTopologyView.describe(node.cpuTopology) },
            "runtimeLoad" to field("runtimeLoad", emptyMap<String, Any?>()) { node.backend.loadSummary + ("streamingPrefetch" to node.backend.prefetchStats()) },
            "threads" to mapOf("decode" to node.backend.loadedThreads.takeIf { node.backend.models.isNotEmpty() },
                "batch" to node.backend.loadedThreadsBatch.takeIf { node.backend.models.isNotEmpty() }),
            "cpuWindowMs" to window, "processCpuPercent" to if (window > 0) ((cpu - previousCpu) * 100.0 / window / cpus).coerceIn(0.0, 100.0) else -1.0,
            "ramAvailableBytes" to field("ramAvailable", memory.availMem) { node.modelStorage.availableRam() }, "ramTotalBytes" to memory.totalMem, "lowMemory" to memory.lowMemory,
            "processRssBytes" to bytes("VmRSS"), "processPeakRssBytes" to bytes("VmHWM"), "processRssFileBytes" to bytes("RssFile"),
            "processRssAnonBytes" to bytes("RssAnon"), "processMajorFaults" to field("majorFaults", -1L) { majorFaults() },
            "storageFreeBytes" to field("storage", -1L) { node.context.filesDir.usableSpace },
            "storageTotalBytes" to field("storage", -1L) { node.context.filesDir.totalSpace },
            "speechModel" to field("speechModel", null as Map<String, Any?>?) { node.modelStorage.speechStatus() },
            "voiceModel" to field("voiceModel", null as Map<String, Any?>?) { node.voiceModels.memoryStatus(node.ttsEngine.loaded()) },
            "queueBusy" to node.engine.scheduler.busy(), "batteryPercent" to if (level >= 0 && scale > 0) level * 100 / scale else -1,
            "batteryTemperatureC" to SnapshotFields.celsiusFromTenths(batteryTenths),
            "thermalStatus" to field("thermalStatus", -1) { if (Build.VERSION.SDK_INT >= 29) node.context.getSystemService(PowerManager::class.java).currentThermalStatus else -1 },
            "temperatures" to field("temperatures", emptyList<Map<String, Any?>>()) { temperatures.snapshot(batteryTenths?.div(10.0)) },
            "hardware" to mapOf("device" to Build.MODEL, "android" to Build.VERSION.RELEASE, "abis" to Build.SUPPORTED_ABIS.toList()))
        if (failures.isNotEmpty()) values["readErrors"] = failures
        cached = SnapshotFields.finite(values) as Map<String, Any>
        previousWall = now; previousCpu = cpu; cachedAt = now
        return cached
    }

    /** Kernel counter since process start, read on each snapshot; -1 when /proc is unavailable. */
    private fun majorFaults(): Long = runCatching { nodellm.core.ProcessStat.majorFaults(File("/proc/self/stat").readText()) }.getOrNull() ?: -1L

    /** Status "Runtime": the active inference device with its detail (CPU variant or GPU name), not only what is installed. */
    private fun runtimeLabel(): String =
        if (node.backend.loadedDevice == nodellm.core.InferenceDevice.GPU) "llama.cpp OpenCL GPU · ${node.gpu.probe().device}"
        else CpuBackend.report["variant"]?.let { "llama.cpp CPU · $it" } ?: "llama.cpp CPU"
}
