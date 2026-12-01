package nodellm.core

/** Decode and prompt-processing (batch) thread counts. Both are passed to llama.cpp as separate parameters. */
data class ThreadSettings(val decode: Int, val batch: Int)

object ThreadPlanning {
    const val MIN_THREADS = 1
    /** Heterogeneous SoCs: performance clusters only, capped where the measured phone stops gaining. */
    const val MAX_PERFORMANCE_THREADS = 8
    /** Homogeneous or unknown layouts keep the historical default: half the CPUs, between 1 and 4. */
    const val MAX_HOMOGENEOUS_THREADS = 4

    /**
     * Logical CPUs outside the lowest-clock cluster; every CPU on homogeneous or unknown layouts.
     * Measured on a 4+4 SoC: 8 decode threads fell to 0.18 tok/s and 8 prompt threads to about 41 tok/s (4 threads: about 240),
     * so the lowest-clock (LITTLE) cluster never counts toward automatic planning.
     */
    fun performanceCores(topology: CpuTopology): Int =
        if (topology.heterogeneous) topology.clusters.dropLast(1).sumOf { it.cores.size } else topology.logicalCpus

    fun decodeThreads(topology: CpuTopology): Int =
        if (topology.heterogeneous) performanceCores(topology).coerceIn(MIN_THREADS, MAX_PERFORMANCE_THREADS)
        else (topology.logicalCpus / 2).coerceIn(MIN_THREADS, MAX_HOMOGENEOUS_THREADS)

    /** Prompt processing is compute-bound and follows the performance cores by default. */
    fun defaults(topology: CpuTopology): ThreadSettings = decodeThreads(topology).let { ThreadSettings(it, it) }

    /**
     * Automatic planning ignores any stored batch value: both counts come from [defaults], so the LITTLE cluster is never used.
     * Manual planning keeps the saved values; [batchOverride] 0 means "same as decode".
     */
    fun resolve(automatic: Boolean, threads: Int, batchOverride: Int, topology: CpuTopology): ThreadSettings {
        if (automatic) return defaults(topology)
        return ThreadSettings(threads, if (batchOverride == 0) threads else batchOverride)
    }

    /** A manual count above the performance cores of a heterogeneous SoC is still used; the master UI shows a warning. */
    fun exceedsPerformanceCores(threads: Int, topology: CpuTopology): Boolean =
        topology.heterogeneous && threads > performanceCores(topology)
}
