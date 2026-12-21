package nodellm.core

/** Voice package RAM: the estimate scales with the package size, a measured delta wins, and the status view names the state. */
fun main() {
    val reference = TtsCatalog.SUPERTONIC_3_INT8.bytes
    check(reference == TtsMemory.REFERENCE_PACKAGE_BYTES) { "the reference size must be the catalog package: $reference" }
    check(TtsMemory.estimateBytes(reference) == TtsMemory.REFERENCE_PEAK_BYTES) { "the estimate reproduces the measured run" }
    check(TtsMemory.estimateBytes(reference * 2) == TtsMemory.REFERENCE_PEAK_BYTES * 2) { "linear in the package bytes" }
    check(TtsMemory.estimateBytes(1) > 0) { "a tiny package still has a figure" }
    val largest = 16L * 2_000_000_000L // the manifest limit: 16 files of 2 GB
    val exact = java.math.BigInteger.valueOf(largest).multiply(java.math.BigInteger.valueOf(TtsMemory.REFERENCE_PEAK_BYTES))
        .divide(java.math.BigInteger.valueOf(reference))
    check(exact.toLong() == TtsMemory.estimateBytes(largest)) { "no overflow at the manifest limit: exact ${exact}" }
    check(TtsMemory.REFERENCE_PEAK_BYTES / (1L shl 20) == 298L) { "298 MiB measured" }

    // Selection: a positive measurement is used and labelled measured; otherwise the estimate; invalid measurements are ignored.
    val estimated = TtsMemory.figure(reference, null)
    check(estimated == TtsMemory.Figure(TtsMemory.REFERENCE_PEAK_BYTES, TtsMemory.BASIS_ESTIMATE))
    check(TtsMemory.figure(reference, 0L).basis == TtsMemory.BASIS_ESTIMATE && TtsMemory.figure(reference, -5L).basis == TtsMemory.BASIS_ESTIMATE)
    val measured = TtsMemory.figure(reference, 250L shl 20)
    check(measured == TtsMemory.Figure(250L shl 20, TtsMemory.BASIS_MEASURED)) { "a measured delta is labelled measured" }

    // Status view: states, the figure only while loaded, no paths, the idle timeout in seconds.
    val none = TtsMemory.status(null, null, null, loaded = false, idleUnloadSeconds = 300)
    check(none["state"] == "none" && none["loaded"] == false && none["residentBytes"] == null && none["basis"] == null && none["estimateBytes"] == null)
    val unloaded = TtsMemory.status("supertonic-3-int8", "Supertonic 3 (int8)", reference, loaded = false, idleUnloadSeconds = 300)
    check(unloaded["state"] == "unloaded" && unloaded["loaded"] == false && unloaded["residentBytes"] == null)
    check(unloaded["estimateBytes"] == TtsMemory.REFERENCE_PEAK_BYTES && unloaded["basis"] == "estimate" && unloaded["idleUnloadSeconds"] == 300L)
    val loaded = TtsMemory.status("supertonic-3-int8", "Supertonic 3 (int8)", reference, loaded = true, idleUnloadSeconds = 300)
    check(loaded["state"] == "loaded" && loaded["loaded"] == true && loaded["residentBytes"] == TtsMemory.REFERENCE_PEAK_BYTES && loaded["basis"] == "estimate")
    val withMeasure = TtsMemory.status("supertonic-3-int8", "Supertonic 3 (int8)", reference, loaded = true, idleUnloadSeconds = 300, measuredBytes = 1L shl 28)
    check(withMeasure["residentBytes"] == 1L shl 28 && withMeasure["basis"] == "measured")
    check(TtsMemory.status("x", "n", reference, loaded = true, idleUnloadSeconds = 1, measuredBytes = 0L)["basis"] == "estimate")
    println("TtsMemoryChecks passed")
}
