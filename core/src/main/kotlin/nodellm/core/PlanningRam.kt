package nodellm.core

/**
 * The one free-RAM figure every planner uses (load plan, library verdicts, KV format choice, thread tuning, streaming reserve): the kernel's
 * MemAvailable, the number the native loader itself plans against, and the platform manager's figure only when MemAvailable cannot be read.
 * Two sources disagree by tens to hundreds of MiB on a phone, so mixing them made the UI verdict and the load disagree.
 */
object PlanningRam {
    /** [procMemAvailable] is MemAvailable in bytes or null when unreadable; [platformAvailable] reads the platform manager's figure, only when needed. */
    fun available(procMemAvailable: Long?, platformAvailable: () -> Long): Long = procMemAvailable?.takeIf { it > 0 } ?: platformAvailable()

    /** Diagnostic line naming both readings and the one in use; logged once per load, never used to plan. */
    fun describe(procMemAvailable: Long?, platformAvailable: Long): String {
        val mib = { bytes: Long -> bytes shr 20 }
        val used = if (procMemAvailable?.takeIf { it > 0 } != null) "MemAvailable" else "platform"
        return "ram source=$used MemAvailable=${procMemAvailable?.let { "${mib(it)} MiB" } ?: "unreadable"} platform=${mib(platformAvailable)} MiB"
    }
}
