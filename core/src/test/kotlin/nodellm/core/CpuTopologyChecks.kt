package nodellm.core

fun main() {
    fun cores(vararg clocks: Long?) = clocks.mapIndexed { index, clock -> CpuCore(index, clock) }
    fun shape(topology: CpuTopology) = topology.clusters.map { it.cores.size }

    // Phone-like 1+3+4 (one prime, three big, four LITTLE): clusters ordered fastest first.
    val tri = CpuTopologyClassifier.classify(cores(3_050_000, 2_850_000, 2_850_000, 2_850_000, 1_800_000, 1_800_000, 1_800_000, 1_800_000), 8)
    check(tri.discovered && tri.heterogeneous && shape(tri) == listOf(1, 3, 4)) { "1+3+4 layout: ${shape(tri)}" }
    check(tri.clusters.map { it.maxFrequencyKHz } == listOf(3_050_000L, 2_850_000L, 1_800_000L))
    check(ThreadPlanning.decodeThreads(tri) == 4 && ThreadPlanning.defaults(tri) == ThreadSettings(4, 4)) { "1+3+4 defaults exclude LITTLE" }

    // 2+6: two LITTLE cores at a lower clock; six performance cores remain.
    val twoSix = CpuTopologyClassifier.classify(cores(*Array<Long?>(8) { if (it < 2) 1_400_000L else 2_400_000L }), 8)
    check(shape(twoSix) == listOf(6, 2) && ThreadPlanning.decodeThreads(twoSix) == 6) { "2+6 keeps the six performance cores" }
    // Ten cores with nine performance cores: the default is capped at 8.
    val wideBig = CpuTopologyClassifier.classify(cores(*Array<Long?>(10) { if (it < 9) 2_800_000L else 1_600_000L }), 10)
    check(shape(wideBig) == listOf(9, 1) && ThreadPlanning.decodeThreads(wideBig) == 8) { "heterogeneous default is capped at 8" }

    // 4+4 with a clear clock gap: four LITTLE excluded, four performance threads.
    val fourFour = CpuTopologyClassifier.classify(cores(2_000_000, 2_000_000, 2_000_000, 2_000_000, 1_000_000, 1_000_000, 1_000_000, 1_000_000), 8)
    check(shape(fourFour) == listOf(4, 4) && ThreadPlanning.decodeThreads(fourFour) == 4)

    // Eight identical cores keep the historical homogeneous default (half the CPUs, at most 4).
    val identical = CpuTopologyClassifier.classify(cores(*Array<Long?>(8) { 2_000_000L }), 8)
    check(!identical.heterogeneous && shape(identical) == listOf(8) && ThreadPlanning.decodeThreads(identical) == 4)
    check(ThreadPlanning.decodeThreads(CpuTopologyClassifier.classify(cores(2_000_000, 2_000_000), 2)) == 1)

    // Small clock noise (under the 5% split ratio) stays in one cluster; a real gap splits.
    check(shape(CpuTopologyClassifier.classify(cores(2_000_000, 1_960_000, 1_950_000), 3)) == listOf(3))
    check(shape(CpuTopologyClassifier.classify(cores(2_000_000, 1_800_000), 2)) == listOf(1, 1))

    // Unreadable or inconsistent sysfs data falls back to availableProcessors as one unknown cluster.
    for (unreadable in listOf<List<CpuCore>?>(null, emptyList(), cores(2_000_000, null), listOf(CpuCore(0, 1L), CpuCore(0, 2L)), listOf(CpuCore(-1, 1L)))) {
        val fallback = CpuTopologyClassifier.classify(unreadable, 6)
        check(!fallback.discovered && !fallback.heterogeneous && fallback.logicalCpus == 6 && shape(fallback) == listOf(6)) { "fallback for $unreadable" }
        check(ThreadPlanning.decodeThreads(fallback) == 3)
    }
    check(CpuTopologyClassifier.discover({ error("unreadable") }, 1).let { !it.discovered && ThreadPlanning.decodeThreads(it) == 1 })
    check(CpuTopologyClassifier.discover({ listOf(CpuCore(0, 2_000_000), CpuCore(1, 1_000_000)) }, 2).heterogeneous)

    // Manual planning keeps the saved value; batch 0 follows decode; explicit batch is independent.
    check(ThreadPlanning.resolve(false, 3, 0, tri) == ThreadSettings(3, 3))
    check(ThreadPlanning.resolve(false, 3, 6, tri) == ThreadSettings(3, 6))
    check(ThreadPlanning.resolve(true, 1, 0, tri) == ThreadSettings(4, 4))
    // Automatic planning never uses the LITTLE cluster, even when a stored batch value asks for more threads.
    check(ThreadPlanning.resolve(true, 1, 2, tri) == ThreadSettings(4, 4) && ThreadPlanning.resolve(true, 1, 8, fourFour) == ThreadSettings(4, 4))
    check(ThreadPlanning.performanceCores(tri) == 4 && ThreadPlanning.performanceCores(twoSix) == 6 && ThreadPlanning.performanceCores(identical) == 8)
    // Manual counts are kept, and only a heterogeneous SoC warns when they exceed the performance cores.
    check(ThreadPlanning.resolve(false, 8, 0, fourFour) == ThreadSettings(8, 8) && ThreadPlanning.exceedsPerformanceCores(8, fourFour))
    check(!ThreadPlanning.exceedsPerformanceCores(4, fourFour) && !ThreadPlanning.exceedsPerformanceCores(8, identical))
    check(ThreadPlanning.exceedsPerformanceCores(5, tri) && !ThreadPlanning.exceedsPerformanceCores(4, tri))

    // Presets saved before the thread fields read as manual with batch following decode.
    val legacy = com.google.gson.Gson().fromJson("""{"contextSize":2048,"threads":4,"systemPrompt":"","generation":{"maximumTokens":512}}""", ModelPreset::class.java)
    check(!legacy.automaticThreads && legacy.batchThreads == 0 && legacy.threads == 4)
    check(ThreadPlanning.resolve(legacy.automaticThreads, legacy.threads, legacy.batchThreads, tri) == ThreadSettings(4, 4))
    check(runCatching { ModelPreset(batchThreads = 33).validate() }.isFailure)

    val described = CpuTopologyView.describe(tri)
    check(described["heterogeneous"] == true && (described["clusters"] as List<*>).size == 3)
    println("CPU topology passed: 1+3+4, 2+6, 4+4, identical, unreadable fallback, manual and automatic thread plans")
}
