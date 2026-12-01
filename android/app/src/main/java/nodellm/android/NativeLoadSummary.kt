package nodellm.android

import nodellm.core.BufferBytes
import nodellm.core.LoadedRuntime
import nodellm.core.RuntimeLoadSummary

/** Reads the llama breakdown and retained log lines after a load; a failed read yields empty rows, never an error. */
internal object NativeLoadSummary {
    fun capture(backend: NativeBackend, handle: Long, loaded: LoadedRuntime): Map<String, Any?> {
        val breakdown = runCatching { RuntimeLoadSummary.parseBreakdown(backend.nativeBuffers(handle)?.toList().orEmpty()) }.getOrDefault(emptyList<BufferBytes>())
        val lines = runCatching { backend.nativeLogLines().toList() }.getOrDefault(emptyList())
        return RuntimeLoadSummary.build(CpuBackend.report["variant"] as? String, loaded, breakdown, lines)
    }

    /** Load mode names in the order of native/load-mode.hpp (LoadMode values). */
    private val LOAD_MODES = listOf("UNKNOWN", "RESIDENT", "PLAIN_MMAP", "BLOCK_STREAM", "EXPERT_MAP")

    /** Load mode, streamed-weight diagnostics and budget (order fixed in native/stream-weights.hpp); empty when the native side reported none. */
    fun prefetch(values: LongArray?): Map<String, Any?> {
        if (values == null || values.size != 21 || values[19] == 0L) return emptyMap()
        return linkedMapOf("ringSlots" to values[0], "slotBytes" to values[1], "residentLayers" to values[2],
            "streamedLayers" to values[3], "residentBytes" to values[4], "streamedBytesPerPass" to values[5],
            "fits" to (values[6] == 1L), "passes" to values[7], "reads" to values[8], "bytesRead" to values[9],
            "readNanos" to values[10], "waitNanos" to values[11], "lastPassBytes" to values[12],
            "lastPassWaitNanos" to values[13], "expertMapping" to (values[14] == 1L), "mappedExpertBytes" to values[15],
            "decodeTokens" to values[16], "majorFaults" to values[17], "minorFaults" to values[18],
            "loadMode" to LOAD_MODES.getOrElse(values[19].toInt()) { "UNKNOWN" }, "budgetBytes" to values[20])
    }

    fun log(name: String, prefetch: Map<String, Any?>) = android.util.Log.i("NodeLLM", describe(name, prefetch))

    /** One log line for a finished load: the mode the native loader chose and its numbers (MiB). */
    fun describe(name: String, prefetch: Map<String, Any?>): String {
        val mode = prefetch["loadMode"] as? String ?: "RESIDENT"
        fun mib(key: String): Long = ((prefetch[key] as? Number)?.toLong() ?: 0L) shr 20
        return "load $name: mode=$mode budget=${mib("budgetBytes")} MiB resident=${mib("residentBytes")} MiB " +
            "mappedExperts=${mib("mappedExpertBytes")} MiB ringSlots=${prefetch["ringSlots"] ?: 0} slot=${mib("slotBytes")} MiB"
    }
}
