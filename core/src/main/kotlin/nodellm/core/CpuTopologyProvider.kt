package nodellm.core

/**
 * Holds the CPU layout and retries discovery while only the fallback is known (sysfs can be unreadable early or under a
 * restrictive policy). A discovered layout is kept for the life of the node; failed attempts are at least [retryMillis] apart.
 */
class CpuTopologyProvider(private val source: CpuFrequencySource, private val logicalCpus: Int, private val retryMillis: Long = 5_000L,
                          private val clock: () -> Long = { System.nanoTime() / 1_000_000L }) {
    @Volatile private var topology: CpuTopology? = null
    private var lastAttempt = 0L

    /** Number of discovery attempts so far (diagnostics and tests). */
    @Volatile var attempts = 0; private set

    fun current(): CpuTopology {
        topology?.takeIf { it.discovered }?.let { return it }
        synchronized(this) {
            topology?.takeIf { it.discovered }?.let { return it }
            val known = topology
            val now = clock()
            if (known != null && now - lastAttempt < retryMillis) return known
            lastAttempt = now; attempts++
            return CpuTopologyClassifier.discover(source, logicalCpus).also { topology = it }
        }
    }
}
