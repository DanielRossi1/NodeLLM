package nodellm.core

/** One online logical CPU and its maximum clock in kHz; null when cpufreq is not readable for it. */
data class CpuCore(val id: Int, val maxFrequencyKHz: Long?)

/** Logical CPUs that share one maximum clock, which is how big.LITTLE/DynamIQ clusters appear in cpufreq. */
data class CpuCluster(val maxFrequencyKHz: Long?, val cores: List<Int>)

/** Platform adapter for per-core clocks; null means unreadable. Host tests inject synthetic topologies. */
fun interface CpuFrequencySource { fun cores(): List<CpuCore>? }

/** [clusters] are ordered from the highest to the lowest clock. [discovered] is false when the layout is a fallback. */
data class CpuTopology(val clusters: List<CpuCluster>, val logicalCpus: Int, val discovered: Boolean) {
    val heterogeneous: Boolean get() = clusters.size > 1
}

object CpuTopologyClassifier {
    /** Adjacent clock levels closer than this ratio belong to the same cluster (cpufreq reports one value per cluster). */
    const val SPLIT_RATIO = 1.05

    fun classify(cores: List<CpuCore>?, logicalCpus: Int): CpuTopology {
        val fallback = CpuTopology(listOf(CpuCluster(null, (0 until logicalCpus.coerceAtLeast(1)).toList())), logicalCpus.coerceAtLeast(1), false)
        if (cores.isNullOrEmpty() || cores.any { it.maxFrequencyKHz == null || it.maxFrequencyKHz <= 0 || it.id < 0 }) return fallback
        if (cores.map { it.id }.toSet().size != cores.size) return fallback
        val groups = mutableListOf<MutableList<CpuCore>>()
        for (core in cores.sortedWith(compareByDescending<CpuCore> { it.maxFrequencyKHz }.thenBy { it.id })) {
            val current = groups.lastOrNull()
            if (current == null || current.first().maxFrequencyKHz!!.toDouble() / core.maxFrequencyKHz!! > SPLIT_RATIO) groups += mutableListOf(core)
            else current += core
        }
        val clusters = groups.map { group -> CpuCluster(group.first().maxFrequencyKHz, group.map { it.id }.sorted()) }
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
        "clusters" to topology.clusters.map { mapOf("maxFrequencyKHz" to it.maxFrequencyKHz, "cores" to it.cores) })
}
