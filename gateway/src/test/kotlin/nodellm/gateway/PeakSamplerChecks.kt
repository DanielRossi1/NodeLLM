package nodellm.gateway

/** The benchmark's resident-set sampler ends quietly on stop (an uncaught interrupt once killed the phone app) and reports the peak over its baseline. */
fun main() {
    val uncaught = java.util.concurrent.atomic.AtomicReference<Throwable?>()
    val previous = Thread.getDefaultUncaughtExceptionHandler()
    Thread.setDefaultUncaughtExceptionHandler { _, error -> uncaught.set(error) }
    try {
        var value = 10_240L
        val sampler = PeakSampler({ value }, 5)
        sampler.reset(2_048L)
        Thread.sleep(40); value = 30_720L; Thread.sleep(40); value = 12_000L; Thread.sleep(40)
        check(sampler.peakOverBaselineMb() == 28L) { "peak over baseline: ${sampler.peakOverBaselineMb()}" }
        sampler.stop(); sampler.stop()
        Thread.sleep(50)
        check(!sampler.alive() && uncaught.get() == null) { "stop is quiet: ${uncaught.get()}" }
        check(TtsBench.parseVmRssKb(sequenceOf("VmPeak:\t 99 kB", "VmRSS:\t  12345 kB")) == 12_345L)
        check(TtsBench.parseVmRssKb(emptySequence()) == 0L) { "a missing VmRSS line reads as 0" }
    } finally { Thread.setDefaultUncaughtExceptionHandler(previous) }
    sinkTimeChecks(); synthesisThreadChecks()
    println("PeakSamplerChecks passed")
}

/** Time inside a blocking sink is not counted as synthesis time (the phone's first read-aloud reported RTF 1.34 because playback back-pressure was included). */
fun sinkTimeChecks() {
    var now = 0L
    val sink = SinkTime { now }
    sink.measure { now += 700 }
    now += 300
    check(sink.measure { now += 100; "x" } == "x" && sink.nanos == 800L) { "${sink.nanos}" }
    runCatching { sink.measure { now += 50; error("sink failed") } }
    check(sink.nanos == 850L) { "time is counted when the sink throws" }
}

/** Synthesis threads follow the performance cores, one fewer so a core stays free; an explicit setting wins up to the maximum. */
fun synthesisThreadChecks() {
    check(SpeechThreads.planSynthesis(0, 4) == SpeechThreads.CONCURRENT_SYNTHESIS && SpeechThreads.planSynthesis(0, 2) == 1 && SpeechThreads.planSynthesis(0, 1) == 1 && SpeechThreads.planSynthesis(0, 8) == SpeechThreads.CONCURRENT_SYNTHESIS)
    check(SpeechThreads.planSynthesis(2, 4) == 2 && SpeechThreads.planSynthesis(9, 4) == SpeechThreads.MAXIMUM)
    val topology = nodellm.core.CpuTopology(listOf(nodellm.core.CpuCluster(2_400_000, listOf(4, 5, 6, 7)), nodellm.core.CpuCluster(1_800_000, listOf(0, 1, 2, 3))), 8, true)
    check(TtsCpuSets.performanceMask(topology) == 0xF0L && TtsCpuSets.options(topology).map { it.first } == listOf("free", "perf"))
    val flat = nodellm.core.CpuTopology(listOf(nodellm.core.CpuCluster(null, listOf(0, 1, 2, 3))), 4, false)
    check(TtsCpuSets.performanceMask(flat) == 0L && TtsCpuSets.mask(listOf(0, 2, 70)) == 5L) { "no restriction on a flat layout; ids above 62 are ignored" }
}
