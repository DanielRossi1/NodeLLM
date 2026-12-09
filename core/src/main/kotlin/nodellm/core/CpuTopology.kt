package nodellm.core

/**
 * One online logical CPU. [maxFrequencyKHz] comes from cpufreq and [capacity] from the kernel energy model (cpu_capacity);
 * each is null when its source is not readable for that CPU.
 */
data class CpuCore(val id: Int, val maxFrequencyKHz: Long?, val capacity: Int? = null)

/** Logical CPUs of one performance class, which is how big.LITTLE/DynamIQ clusters appear in cpufreq or cpu_capacity. */
data class CpuCluster(val maxFrequencyKHz: Long?, val cores: List<Int>, val capacity: Int? = null)

/** Platform adapter for per-core clocks; null means unreadable. Host tests inject synthetic topologies. */
fun interface CpuFrequencySource { fun cores(): List<CpuCore>? }

/** [clusters] are ordered from the highest to the lowest clock. [discovered] is false when the layout is a fallback. */
data class CpuTopology(val clusters: List<CpuCluster>, val logicalCpus: Int, val discovered: Boolean) {
    val heterogeneous: Boolean get() = clusters.size > 1
}

object CpuTopologyClassifier {
    /** Adjacent clock levels closer than this ratio belong to the same cluster (cpufreq reports one value per cluster). */
    const val SPLIT_RATIO = 1.05

    /**
     * Clusters by cpufreq clock when every core has one, otherwise by cpu_capacity when every core has that; with neither the
     * result is the one-cluster fallback with [CpuTopology.discovered] false.
     */
    fun classify(cores: List<CpuCore>?, logicalCpus: Int): CpuTopology {
        val fallback = CpuTopology(listOf(CpuCluster(null, (0 until logicalCpus.coerceAtLeast(1)).toList())), logicalCpus.coerceAtLeast(1), false)
        if (cores.isNullOrEmpty() || cores.any { it.id < 0 } || cores.map { it.id }.toSet().size != cores.size) return fallback
        val byClock = cores.all { (it.maxFrequencyKHz ?: 0) > 0 }
        if (!byClock && !cores.all { (it.capacity ?: 0) > 0 }) return fallback
        val level = { core: CpuCore -> if (byClock) core.maxFrequencyKHz!! else core.capacity!!.toLong() }
        val groups = mutableListOf<MutableList<CpuCore>>()
        for (core in cores.sortedWith(compareByDescending<CpuCore> { level(it) }.thenBy { it.id })) {
            val current = groups.lastOrNull()
            if (current == null || level(current.first()).toDouble() / level(core) > SPLIT_RATIO) groups += mutableListOf(core)
            else current += core
        }
        val clusters = groups.map { group -> CpuCluster(group.first().maxFrequencyKHz.takeIf { byClock }, group.map { it.id }.sorted(), group.first().capacity) }
        return CpuTopology(clusters, cores.size, true)
    }

    /** Uses [source] when it yields cores; any failure or unreadable clock falls back to [logicalCpus] as one cluster. */
    fun discover(source: CpuFrequencySource, logicalCpus: Int): CpuTopology =
        classify(runCatching { source.cores() }.getOrNull(), logicalCpus)
}

/** JSON-ready view of a topology for diagnostics; clocks are in kHz as reported by cpufreq. */
object CpuTopologyView {
    fun describe(topology: CpuTopology): Map<String, Any?> = mapOf(
        "discovered" to topology.discovered, "logicalCpus" to topology.logicalCpus, "heterogeneous" to topology.heterogeneous,
        "clusters" to topology.clusters.map { mapOf("maxFrequencyKHz" to it.maxFrequencyKHz, "capacity" to it.capacity, "cores" to it.cores) })
}
