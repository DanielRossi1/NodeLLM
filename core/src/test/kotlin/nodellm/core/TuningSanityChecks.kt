package nodellm.core

private fun ev(threads: Int, samples: List<Double>, phase: String = "decode") = TuningStats.evidence(phase, threads, samples)

fun main() {
    val gb = 1_000_000_000L
    // Measured on the phone after the timing fix: decode 4 wins over 1 and 2 by more than the margin.
    val measured = listOf(ev(1, listOf(6.3, 6.4, 6.35)), ev(2, listOf(8.0, 8.1, 8.03)), ev(4, listOf(8.7, 8.75, 8.72)))
    check(TuningSanity.decodeProblem(measured, chosen = 4, defaultThreads = 4, weightBytes = gb) == null) { "a plausible faster winner is kept" }
    check(TuningSanity.decodeProblem(measured, chosen = 1, defaultThreads = 4, weightBytes = gb) == "not-faster-than-default") {
        "a winner slower than the current default is rejected"
    }
    check(TuningSanity.decodeProblem(measured, chosen = 2, defaultThreads = 4, weightBytes = gb) == "not-faster-than-default") {
        "a tie inside the margin does not switch away from the default"
    }
    check(TuningSanity.decodeProblem(measured, chosen = 4, defaultThreads = 2, weightBytes = gb) == null) { "a default that is not the winner counts as the baseline" }
    check(TuningSanity.decodeProblem(measured, chosen = 4, defaultThreads = 3, weightBytes = gb) == null) { "an unmeasured default is not compared" }

    // A DRAM ceiling of 100 GB/s over 1 GB of weights is 100 tokens per second: faster samples are implausible.
    val fast = listOf(ev(1, listOf(150.0, 151.0, 150.5)), ev(2, listOf(90.0, 91.0, 90.5)))
    check(TuningSanity.decodeProblem(fast, chosen = 1, defaultThreads = 2, weightBytes = gb) == "implausible-speed") { "above the bandwidth ceiling" }
    check(TuningSanity.decodeProblem(listOf(ev(2, listOf(90.0, 91.0, 90.5))), chosen = 2, defaultThreads = 2, weightBytes = gb) == null) { "below the ceiling is not rejected" }
    check(TuningSanity.decodeProblem(fast, chosen = 1, defaultThreads = 2, weightBytes = 0L) == null) { "unknown size gives no ceiling" }

    val identical = listOf(ev(1, listOf(5.0, 5.0, 5.0)), ev(2, listOf(8.0, 8.1, 8.2)))
    check(TuningSanity.decodeProblem(identical, chosen = 2, defaultThreads = 1, weightBytes = gb) == "identical-samples") { "identical samples are a timer symptom" }

    // Rejected candidates and prompt-phase evidence never take part in the decode rules.
    val rejected = listOf(ev(1, listOf(0.0, 6.0, 7.0)), ev(4, listOf(8.7, 8.75, 8.72)), ev(2, listOf(50.0, 50.0), phase = "batch"))
    check(TuningSanity.decodeProblem(rejected, chosen = 4, defaultThreads = 4, weightBytes = gb) == null) { "invalid and batch-phase samples are ignored" }
    println("TuningSanityChecks passed")
}
