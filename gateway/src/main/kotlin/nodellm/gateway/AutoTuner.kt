package nodellm.gateway

import nodellm.core.*

enum class TuningState { TUNED, KEPT }

/** [state] TUNED only when both phases were fully measured; any other outcome is not stored (see TuningRunner). */
data class TuningOutcome(val state: TuningState, val decode: Int, val batch: Int, val evidence: List<CandidateEvidence>, val stopReason: String)

/** One phase's sweep: the raw choice among accepted candidates, and why the sweep stopped early (null when every candidate was measured). */
private data class PhaseSweep(val chosen: Int?, val stop: String?)

/**
 * Sweeps decode threads, then prompt threads at the chosen decode count. Stops with the current values when queued work
 * arrives or the device is thermally limited. When the time budget ends, a phase that was not fully measured keeps its
 * current value; a fully measured phase may still change, but the outcome is then not stored as final.
 */
class AutoTuner(private val host: TuningHost, private val topology: CpuTopology, private val currentDecode: Int, private val currentBatch: Int,
                private val yielding: () -> Boolean, private val weightBytes: Long = 0L,
                private val clock: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private enum class Gate { YIELDED, THERMAL, BUDGET }
    private val evidence = mutableListOf<CandidateEvidence>()
    private var halt: Gate? = null
    private var startCelsius: Double? = null
    private var thermalReason = ""

    fun run(): TuningOutcome {
        // An unreadable topology gives no candidates: the plan default stays and nothing is measured (see TuningCandidates).
        if (TuningCandidates.decode(topology).isEmpty()) return TuningOutcome(TuningState.KEPT, currentDecode, currentBatch, emptyList(), "topology-unreadable")
        val deadline = clock() + TuningPolicy.BUDGET_MILLIS
        startCelsius = host.thermal().cpuCelsius
        try {
            val decodeSweep = sweep("decode", TuningCandidates.decode(topology), deadline, { it to it }, { tokensPerSecond(it[3], it[2]) })
            if (decodeSweep.chosen != null && decodeSweep.stop == null && !aborted()) {
                TuningSanity.decodeProblem(evidence, decodeSweep.chosen, currentDecode, weightBytes)?.let { return keep("sanity:$it") }
            }
            val finalDecode = pick("decode", decodeSweep, currentDecode)
            val batchSweep = if (aborted()) PhaseSweep(null, "skipped") else
                sweep("batch", TuningCandidates.batch(topology), deadline, { finalDecode to it }, { tokensPerSecond(it[1], it[0]) })
            if (halt == Gate.YIELDED) return keep("yielded")
            if (halt == Gate.THERMAL) return keep("thermal:$thermalReason")
            val finalBatch = pick("batch", batchSweep, currentBatch)
            val swept = decodeSweep.stop == null && batchSweep.stop == null
            if (swept && decodeSweep.chosen == null && batchSweep.chosen == null) return keep("no accepted candidate")
            // Complete: both sweeps ran to the end and the applied value is an accepted measurement, so the stored result names a measured winner.
            val complete = swept && measured("decode", finalDecode) && measured("batch", finalBatch)
            host.setThreads(finalDecode, finalBatch)
            val reason = if (complete) TuningCache.COMPLETE else "decode:${reason("decode", decodeSweep, currentDecode)};batch:${reason("batch", batchSweep, currentBatch)}"
            return TuningOutcome(if (complete) TuningState.TUNED else TuningState.KEPT, finalDecode, finalBatch, evidence.toList(), reason)
        } catch (error: Exception) {
            host.setThreads(currentDecode, currentBatch)
            throw error
        }
    }

    private fun keep(reason: String): TuningOutcome {
        host.setThreads(currentDecode, currentBatch)
        return TuningOutcome(TuningState.KEPT, currentDecode, currentBatch, evidence.toList(), reason)
    }

    /** The value a phase may use: only a fully measured choice that passes the lower-count guard; otherwise [current]. */
    private fun pick(phase: String, sweep: PhaseSweep, current: Int): Int {
        val chosen = sweep.chosen ?: return current
        if (sweep.stop != null || TuningSanity.lowerProblem(evidence, phase, chosen, current) != null) return current
        return chosen
    }

    /** Why a phase kept its value: the early stop, no accepted candidate, the lower-count guard, or "complete". */
    private fun reason(phase: String, sweep: PhaseSweep, current: Int): String {
        if (sweep.stop != null) return sweep.stop
        val chosen = sweep.chosen ?: return "no-accepted"
        return TuningSanity.lowerProblem(evidence, phase, chosen, current) ?: "complete"
    }

    /** Best accepted candidate of [candidates] for this phase; a candidate cut short by a gate is not scored. */
    private fun sweep(phase: String, candidates: List<Int>, deadline: Long, configure: (Int) -> Pair<Int, Int>,
                      score: (DoubleArray) -> Double): PhaseSweep {
        val phaseEvidence = mutableListOf<CandidateEvidence>()
        var stop: String? = null
        for (candidate in candidates) {
            val (decode, batch) = configure(candidate)
            host.setThreads(decode, batch)
            val scores = mutableListOf<Double>()
            for (run in 0 until TuningPolicy.WARMUP_RUNS + TuningPolicy.MEASURED_RUNS) {
                halt = gate(deadline)
                if (halt != null) break
                val sample = host.bench(TuningPolicy.PROMPT_TOKENS, TuningPolicy.DECODE_TOKENS)
                // An interrupted run has no timing: it is not scored, and the sweep yields at once.
                if (sample.isEmpty()) { halt = Gate.YIELDED; break }
                if (run >= TuningPolicy.WARMUP_RUNS) scores += score(sample)
            }
            if (aborted()) break
            if (halt == Gate.BUDGET && scores.size < TuningPolicy.MEASURED_RUNS) { stop = "budget"; break }
            phaseEvidence += TuningStats.evidence(phase, candidate, scores)
        }
        evidence += phaseEvidence
        // A phase with a single possible candidate is complete once that candidate is measured.
        if (stop == null && !aborted() && phaseEvidence.size < minOf(TuningPolicy.MINIMUM_CANDIDATES, candidates.size)) stop = "few-candidates"
        return PhaseSweep(TuningSelector.choose(phaseEvidence), stop)
    }

    private fun aborted() = halt == Gate.YIELDED || halt == Gate.THERMAL

    private fun measured(phase: String, threads: Int) = evidence.any { it.phase == phase && it.accepted && it.threads == threads }

    private fun gate(deadline: Long): Gate? = when {
        yielding() -> Gate.YIELDED
        thermalStop() -> Gate.THERMAL
        clock() >= deadline -> Gate.BUDGET
        else -> null
    }

    private fun thermalStop(): Boolean {
        thermalReason = TuningThermal.limitReason(host.thermal(), startCelsius) ?: return false
        return true
    }

    private fun tokensPerSecond(tokens: Double, millis: Double): Double = tokens / (millis / 1000.0)
}
