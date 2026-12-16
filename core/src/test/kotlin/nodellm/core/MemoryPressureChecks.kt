package nodellm.core

/**
 * The thread sweep's MemAvailable watch counts only inside a bench. A model load or unload swings MemAvailable (the released
 * model rises it by about 3.1 GiB, the next load then lowers it); those swings happen outside the bench window and must not abort.
 */
fun main() {
    val mib = 1L shl 20

    // Regression: a load swing (rise to 3.1 GiB, then a 400 MiB fall) before any bench must not abort the sweep.
    var loadAvailable = 2_500 * mib
    val duringLoad = MemoryPressure { loadAvailable }
    loadAvailable = 3_100 * mib
    duringLoad.poll()
    loadAvailable = 3_100 * mib - 400 * mib
    duringLoad.poll()
    loadAvailable = 3_100 * mib - 400 * mib
    duringLoad.poll()
    check(!duringLoad.tripped) { "A model load swing (rise, then a 400 MiB fall) must not trip the sweep" }

    // The bench window: the baseline is the reading at arm time; a fall above 300 MiB during the bench trips it for good.
    var benchAvailable = 3_100 * mib
    val duringBench = MemoryPressure { benchAvailable }
    duringBench.arm()
    benchAvailable = 3_100 * mib - 200 * mib
    check(!duringBench.poll()) { "A 200 MiB fall during a bench is below the threshold" }
    benchAvailable = 2_000 * mib
    check(duringBench.poll() && duringBench.tripped) { "A fall above 300 MiB during a bench must trip the sweep" }

    // A load swing after the bench ends does not count: the disarm sample is the last one taken.
    var afterBench = 3_000 * mib
    val afterDisarm = MemoryPressure { afterBench }
    afterDisarm.arm()
    afterDisarm.disarm()
    afterBench = 2_000 * mib
    check(!afterDisarm.poll() && !afterDisarm.tripped) { "A fall after the bench window must not trip the sweep" }

    // A fall in the final moments of a bench still counts: disarm takes one last sample.
    var lastMoment = 3_000 * mib
    val lastSample = MemoryPressure { lastMoment }
    lastSample.arm()
    lastMoment = 2_000 * mib
    lastSample.disarm()
    check(lastSample.tripped) { "A fall before the bench ends must trip the sweep even between polls" }

    println("Memory pressure checks passed: load swings ignored, bench fall trips the watch, bench window bounds the watch")
}
