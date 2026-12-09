package nodellm.core

fun main() {
    fun byCapacity(vararg values: Int?) = values.mapIndexed { index, value -> CpuCore(index, null, value) }
    fun shape(topology: CpuTopology) = topology.clusters.map { it.cores.size }

    // cpufreq unreadable, cpu_capacity readable: 4+4, 1+3+4 and homogeneous layouts classify like the clock path.
    val fourFour = CpuTopologyClassifier.classify(byCapacity(*Array<Int?>(8) { if (it < 4) 1024 else 410 }), 8)
    check(fourFour.discovered && shape(fourFour) == listOf(4, 4) && fourFour.clusters[0].maxFrequencyKHz == null && fourFour.clusters[0].capacity == 1024)
    check(ThreadPlanning.decodeThreads(fourFour) == 4 && ThreadPlanning.performanceCores(fourFour) == 4)
    val tri = CpuTopologyClassifier.classify(byCapacity(*Array<Int?>(8) { if (it == 0) 1024 else if (it < 4) 870 else 480 }), 8)
    check(shape(tri) == listOf(1, 3, 4) && ThreadPlanning.decodeThreads(tri) == 4)
    val flat = CpuTopologyClassifier.classify(byCapacity(*Array<Int?>(8) { 1024 }), 8)
    check(flat.discovered && !flat.heterogeneous && ThreadPlanning.decodeThreads(flat) == 4)

    // Clocks win when both are present; one missing clock falls through to capacity; one missing capacity falls back.
    val both = CpuTopologyClassifier.classify(listOf(CpuCore(0, 2_000_000, 1024), CpuCore(1, 1_000_000, 1024)), 2)
    check(shape(both) == listOf(1, 1) && both.clusters[0].maxFrequencyKHz == 2_000_000L)
    val mixed = CpuTopologyClassifier.classify(listOf(CpuCore(0, 2_000_000, 1024), CpuCore(1, null, 400)), 2)
    check(mixed.discovered && shape(mixed) == listOf(1, 1) && mixed.clusters[0].maxFrequencyKHz == null)
    check(!CpuTopologyClassifier.classify(byCapacity(1024, null), 2).discovered)
    check(!CpuTopologyClassifier.classify(byCapacity(1024, 0), 2).discovered)
    // Both sources missing: documented fallback, shown as not discovered.
    val none = CpuTopologyClassifier.classify(listOf(CpuCore(0, null, null), CpuCore(1, null, null)), 8)
    check(!none.discovered && shape(none) == listOf(8) && CpuTopologyView.describe(none)["discovered"] == false)
    check(CpuTopologyView.describe(fourFour).let { (it["clusters"] as List<*>).size == 2 })

    // Retry: the fallback is not cached; a later successful read replaces it and is then kept without more reads.
    var readable = false; var now = 0L; var reads = 0
    val source = CpuFrequencySource { reads++; if (readable) byCapacity(*Array<Int?>(8) { if (it < 4) 1024 else 410 }) else null }
    val provider = CpuTopologyProvider(source, 8, retryMillis = 1_000L, clock = { now })
    check(!provider.current().discovered && reads == 1)
    check(!provider.current().discovered && reads == 1) { "throttled inside the retry window" }
    now = 1_500; readable = true
    check(provider.current().let { it.discovered && shape(it) == listOf(4, 4) } && reads == 2)
    now = 99_000
    check(provider.current().discovered && reads == 2 && provider.attempts == 2) { "a discovered layout is never re-read" }
    val throwing = CpuTopologyProvider({ error("sysfs") }, 4, 0L, { 0L })
    check(!throwing.current().discovered && !throwing.current().discovered && throwing.attempts == 2)
    println("CPU topology capacity passed: capacity source, precedence, fallback, throttled retry")
}
