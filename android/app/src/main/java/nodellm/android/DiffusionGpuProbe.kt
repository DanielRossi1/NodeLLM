package nodellm.android

/**
 * Same-seed CPU/GPU trial on the loaded model. The GPU context is kept only when its tiny image agrees with the
 * CPU one and runs faster. Only one context is resident at a time, so the trial never holds two copies of the
 * weights. The refusal is written before the GPU load and cleared when that load fails with an error, so a native
 * abort keeps the CPU while an ordinary failure is retried on the next load.
 */
internal class DiffusionGpuProbe(
    private val load: (backend: String) -> Long,
    private val free: (Long) -> Unit,
    private val trial: (Long) -> ByteArray,
    private val writeVerdict: (device: String, approved: Boolean) -> Unit,
    private val clearVerdict: (device: String) -> Unit,
    private val nanoTime: () -> Long = System::nanoTime,
) {
    private class Timed(val rgb: ByteArray, val nanos: Long)

    /** Returns the handle to keep: the GPU one when approved, otherwise a CPU one. */
    fun select(device: String): Long {
        val cpu = load(CPU)
        val cpuTimed = timed(cpu) ?: return cpu
        free(cpu)
        writeVerdict(device, false)
        val gpu = runCatching { load(device) }.getOrElse { clearVerdict(device); return load(CPU) }
        val gpuTimed = timed(gpu)
        val approved = gpuTimed != null && meanAbsDiff(cpuTimed.rgb, gpuTimed.rgb) <= MAX_MEAN_DIFF && gpuTimed.nanos < cpuTimed.nanos
        writeVerdict(device, approved)
        if (approved) return gpu
        free(gpu)
        return load(CPU)
    }

    /** One untimed warm-up (kernel compilation, first page-in) and then one timed run; null when the run fails. */
    private fun timed(handle: Long): Timed? = runCatching {
        trial(handle)
        val start = nanoTime()
        val rgb = trial(handle)
        Timed(rgb, nanoTime() - start)
    }.getOrNull()

    private fun meanAbsDiff(a: ByteArray, b: ByteArray): Int {
        if (a.size != b.size || a.isEmpty()) return Int.MAX_VALUE
        var sum = 0L
        for (i in a.indices) sum += kotlin.math.abs((a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF))
        return (sum / a.size).toInt()
    }

    companion object {
        const val CPU = "cpu"
        const val MAX_MEAN_DIFF = 16
    }
}
