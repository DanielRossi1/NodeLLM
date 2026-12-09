package nodellm.core

/** x10 p-android: thermal bands, trim levels, keep-awake grace, fsync coalescing, ADPF pacing, tuner stamp and context room. */
fun main() {
    // Thermal bands: thresholds from the plan (0.80 / 0.95 / 1.0, status 3 -> HOT, status >= 4 -> CRITICAL), NaN headroom ignored.
    check(ThermalBands.raw(0, 0.5) == ThermalBand.NORMAL && ThermalBands.raw(0, 0.80) == ThermalBand.WARM)
    check(ThermalBands.raw(0, 0.95) == ThermalBand.HOT && ThermalBands.raw(0, 1.0) == ThermalBand.CRITICAL)
    check(ThermalBands.raw(3, 0.1) == ThermalBand.HOT && ThermalBands.raw(4, 0.1) == ThermalBand.CRITICAL && ThermalBands.raw(6, Double.NaN) == ThermalBand.CRITICAL)
    check(ThermalBands.raw(0, Double.NaN) == ThermalBand.NORMAL && ThermalBands.raw(2, Double.NaN) == ThermalBand.WARM)
    check(ThermalBand.entries.map { it.level } == listOf(0, 1, 2, 3) && ThermalBand.of(9) == ThermalBand.NORMAL && ThermalBand.of(2) == ThermalBand.HOT)
    check(ThermalBand.HOT.maxThreadsMinus == 1 && ThermalBand.HOT.pauseMillis == 5 && ThermalBand.CRITICAL.capsThreads == 2 && ThermalBand.CRITICAL.pauseMillis == 30 && ThermalBand.CRITICAL.stopsWarmUp)
    val bands = ThermalBands()
    check(bands.update(0, 0.99) == ThermalBand.HOT) { "rises at once" }
    check(bands.update(0, 0.93) == ThermalBand.HOT) { "inside the hysteresis a band is kept" }
    check(bands.update(0, 0.88) == ThermalBand.WARM) { "falls one band when clearly below" }
    check(bands.update(0, 0.76) == ThermalBand.WARM && bands.update(0, 0.70) == ThermalBand.NORMAL)
    check(bands.update(4, 0.1) == ThermalBand.CRITICAL && bands.update(0, 0.5) == ThermalBand.HOT && bands.update(0, 0.5) == ThermalBand.WARM) { "critical steps down band by band" }

    // Trim levels: nothing while the UI merely hides; the engine is never HARD-trimmed while a request runs.
    check(TrimPolicy.levelFor(5, true) == null && TrimPolicy.levelFor(20, true) == null)
    check(TrimPolicy.levelFor(10, true) == TrimLevel.SOFT && TrimPolicy.levelFor(15, true) == TrimLevel.HARD && TrimPolicy.levelFor(15, false) == TrimLevel.SOFT)
    check(TrimPolicy.levelFor(40, true) == TrimLevel.SOFT && TrimPolicy.levelFor(60, true) == TrimLevel.HARD && TrimPolicy.levelFor(80, false) == TrimLevel.SOFT)

    // Screen: on during streams and for 15 s afterwards, never before the first stream.
    val awake = KeepAwakeGrace()
    check(!awake.keepOn(false, 1_000) && awake.keepOn(true, 2_000) && awake.keepOn(false, 16_999) && !awake.keepOn(false, 17_001))
    check(awake.keepOn(true, 20_000) && awake.keepOn(false, 34_000) && !awake.keepOn(false, 35_001))

    // fsync: first write due, then at most one per 2 s, never while generating, always when forced.
    val sync = FsyncCoalescer()
    check(sync.due(0, false) && !sync.due(1_999, false) && sync.due(2_000, false) && !sync.due(9_000, true) && sync.due(9_000, true, force = true) && !sync.due(9_100, false))

    // ADPF cadence: first boundary reports nothing, gaps above the idle gap restart, the target moves only on a >20 % drift.
    val pacing = AdpfPacing()
    check(pacing.onWork(1_000_000_000) == null)
    val first = pacing.onWork(1_080_000_000)!!
    check(first.actualNanos == 80_000_000L && first.newTargetNanos == 88_000_000L) { "first target = 1.1 x average: $first" }
    check(pacing.onWork(1_160_000_000)!!.newTargetNanos == null) { "stable pace keeps the target" }
    check(pacing.onWork(10_000_000_000) == null && pacing.onWork(10_080_000_000) != null) { "idle gap restarts the interval" }
    check(pacing.onWork(10_080_000_000) == null) { "a non-advancing clock reports nothing" }
    pacing.reset(); check(pacing.onWork(20_000_000_000) == null)
    var drift: AdpfPacing.Report? = null
    val slow = AdpfPacing(); slow.onWork(0); slow.onWork(50_000_000L); var t = 50_000_000L
    repeat(20) { t += 150_000_000L; slow.onWork(t)?.let { if (it.newTargetNanos != null) drift = it } }
    check(drift != null && drift!!.newTargetNanos!! > 100_000_000L) { "a clearly slower pace retargets" }
    check(AdpfPacing.preferPowerEfficiency(true, ThermalBand.NORMAL) && AdpfPacing.preferPowerEfficiency(false, ThermalBand.WARM) && !AdpfPacing.preferPowerEfficiency(false, ThermalBand.NORMAL))

    // Tuner identity: the same epoch passes; a reload with a REUSED handle address, a close, and another model are all refused.
    val started = LoadStamp("model-a", 0x7f00L, 4)
    started.requireCurrent(LoadStamp("model-a", 0x7f00L, 4))
    listOf(LoadStamp("model-a", 0x7f00L, 5), LoadStamp("model-a", 0L, 6), LoadStamp("model-b", 0x7f00L, 4)).forEach { current ->
        check(runCatching { started.requireCurrent(current) }.exceptionOrNull()?.message == TuningGate.MODEL_CHANGED) { "stale stamp accepted: $current" }
    }
    check(TuningGate.stopReason(IllegalStateException(TuningGate.MODEL_CHANGED)) == TuningGate.MODEL_CHANGED && TuningGate.stopReason(RuntimeException("x")) == TuningGate.ERROR)

    // RAM before the lazy context: an existing context needs nothing; a new one needs KV + max(400, 512) MiB.
    val mib = 1L shl 20
    check(TuningGate.hasContextRoom(true, 0, 900 * mib) && TuningGate.hasContextRoom(false, 1_412 * mib, 900 * mib) && !TuningGate.hasContextRoom(false, 1_411 * mib, 900 * mib))
    check(TuningGate.hasContextRoom(false, 512 * mib, null) && !TuningGate.hasContextRoom(false, 511 * mib, null) && !TuningGate.hasContextRoom(false, -1, 0))

    // The post-generation count check reports, it never throws.
    check(PromptTokenCheck.mismatch(10, 10) == null && PromptTokenCheck.mismatch(10, 12)!!.contains("planned 10, native 12"))
    println("Runtime hygiene checks passed: thermal bands, trim levels, keep-awake grace, fsync coalescing, ADPF pacing, tuner stamp, context room")
}
