package nodellm.gateway

import kotlin.math.abs

private fun near(actual: Double, expected: Double, tolerance: Double = 1e-6) = abs(actual - expected) <= tolerance

fun main() {
    // dBFS of a constant signal: full scale is 0 dB, half scale about -6 dB, digital silence is the floor.
    val full = ShortArray(160) { Short.MAX_VALUE }
    check(near(AudioLevel.dbfs(AudioLevel.sumSquares(full), full.size), 20 * kotlin.math.log10(32767.0 / 32768.0))) { "full scale" }
    val half = ShortArray(160) { 16384 }
    check(near(AudioLevel.dbfs(AudioLevel.sumSquares(half), half.size), -6.0206, 1e-3)) { "half scale is -6 dBFS" }
    check(AudioLevel.dbfs(0.0, 160) == AudioLevel.SILENCE_DB && AudioLevel.dbfs(0.0, 0) == AudioLevel.SILENCE_DB) { "silence and empty input floor at -120" }
    check(UtteranceSegmenter.levelDb(half) == AudioLevel.dbfs(AudioLevel.sumSquares(half), half.size)) { "the segmenter reads the shared level" }

    // Throttle: the first chunk is reported at once; then at most one report per interval, of every sample since the last one.
    val reporter = LevelReporter(intervalNanos = 100_000_000L)
    val quiet = ShortArray(1600) { 0 }
    val loud = ShortArray(1600) { 16384 }
    check(reporter.accept(loud, 0L)?.let { near(it, -6.0206, 1e-3) } == true) { "the first chunk is reported at once" }
    check(reporter.accept(quiet, 50_000_000L) == null) { "inside the interval nothing is reported" }
    check(reporter.accept(loud, 90_000_000L) == null) { "a loud chunk inside the interval is kept for the next report" }
    // The report at 100 ms is the level of the three chunks since the first report: one loud, two quiet.
    val window = reporter.accept(quiet, 100_000_000L)
    check(window != null && near(window, -6.0206 - 10 * kotlin.math.log10(3.0), 1e-3)) { "the window averages the loud chunk with the quiet ones: $window" }
    check(reporter.accept(quiet, 150_000_000L) == null)
    check(reporter.accept(quiet, 200_000_000L) == AudioLevel.SILENCE_DB) { "a quiet window is the silence floor" }

    // Ten reports a second at most, however often the chunks arrive (chunks every 20 ms for one second).
    val paced = LevelReporter()
    var reports = 0
    for (step in 0 until 50) if (paced.accept(loud, step * 20_000_000L) != null) reports++
    check(reports in 9..10) { "at most 10 reports a second: $reports" }
    check(LevelReporter.MAXIMUM_REPORTS_PER_SECOND == 10 && LevelReporter.INTERVAL_NANOS == 100_000_000L)

    // Reset: the next chunk is reported at once, even inside the old interval, and the old window is gone.
    paced.reset()
    check(paced.accept(quiet, 1L) == AudioLevel.SILENCE_DB) { "after reset the next chunk is reported at once" }

    // An empty chunk reports nothing when no window has samples.
    check(LevelReporter().accept(ShortArray(0), 0L) == null) { "an empty chunk is not a report" }

    println("AudioLevelChecks OK")
}
