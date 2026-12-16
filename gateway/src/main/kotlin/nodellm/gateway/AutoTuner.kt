package nodellm.gateway

import nodellm.core.*

enum class TuningState { TUNED, KEPT }

/**
 * [state] TUNED only when both phases were fully measured; any other outcome is not stored (see TuningRunner). [decode] and [batch]
 * are the counts in use after the sweep (kept or measured). [benches] counts the bench runs made and [runMillis] their measured time.
 */
data class TuningOutcome(val state: TuningState, val decode: Int, val batch: Int, val evidence: List<CandidateEvidence>, val stopReason: String,
                         val benches: Int = 0, val runMillis: Long = 0L)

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
    private enum class Gate { YIELDED, THERMAL, PRESSURE, BUDGET }
    private val evidence = mutableListOf<CandidateEvidence>()
    private var halt: Gate? = null
    private var thermalReason = ""
    /** Time the current candidate has waited for a cool CPU; reset per candidate, capped by [TuningThermal.COOL_WAIT_MILLIS]. */
    private var coolWaitedMillis = 0L
    /** Measured benchmark time of the whole sweep, both phases: the time budget counts this and never a cool-down wait. */
    private var runMillis = 0L
    private var benches = 0

    fun run(): TuningOutcome {
        // An unreadable topology gives no candidates: the plan default stays and nothing is measured (see TuningCandidates).
        if (TuningCandidates.decode(topology).isEmpty()) return TuningOutcome(TuningState.KEPT, currentDecode, currentBatch, emptyList(), "topology-unreadable")
        try {
            val decodeSweep = sweep("decode", TuningCandidates.decode(topology), { it to it }, { tokensPerSecond(it[3], it[2]) })
            if (decodeSweep.chosen != null && decodeSweep.stop == null && !aborted()) {
                TuningSanity.decodeProblem(evidence, decodeSweep.chosen, currentDecode, weightBytes)?.let { return keep("sanity:$it") }
            }
            val finalDecode = pick("decode", decodeSweep, currentDecode)
            val batchSweep = if (aborted()) PhaseSweep(null, "skipped") else
                sweep("batch", TuningCandidates.batch(topology), { finalDecode to it }, { tokensPerSecond(it[1], it[0]) })
            if (halt == Gate.YIELDED) return keep("yielded")
            if (halt == Gate.THERMAL) return keepThermal(decodeSweep, "thermal:$thermalReason")
            if (halt == Gate.PRESSURE) return keep(TuningGate.MEMORY_PRESSURE)
            val finalBatch = pick("batch", batchSweep, currentBatch)
            val swept = decodeSweep.stop == null && batchSweep.stop == null
            if (swept && decodeSweep.chosen == null && batchSweep.chosen == null) return keep("no accepted candidate")
            // Complete: both sweeps ran to the end and the applied value is an accepted measurement, so the stored result names a measured winner.
            val complete = swept && measured("decode", finalDecode) && measured("batch", finalBatch)
            host.setThreads(finalDecode, finalBatch)
            val reason = if (complete) TuningCache.COMPLETE else "decode:${reason("decode", decodeSweep, currentDecode)};batch:${reason("batch", batchSweep, currentBatch)}"
            return TuningOutcome(if (complete) TuningState.TUNED else TuningState.KEPT, finalDecode, finalBatch, evidence.toList(), reason, benches, runMillis)
        } catch (error: Exception) {
            host.setThreads(currentDecode, currentBatch)
            throw error
        }
    }

    private fun keep(reason: String): TuningOutcome {
        host.setThreads(currentDecode, currentBatch)
        return TuningOutcome(TuningState.KEPT, currentDecode, currentBatch, evidence.toList(), reason, benches, runMillis)
    }

    /**
     * A thermal stop keeps the decode count it measured when its phase holds a full comparison: at least [TuningPolicy.MINIMUM_CANDIDATES]
     * accepted candidates, passing the same sanity and lower-count rules as a completed phase. Otherwise the current count stays.
     * The prompt phase is never applied from a partial sweep; the outcome is KEPT, so nothing is stored.
     */
    private fun keepThermal(decodeSweep: PhaseSweep, reason: String): TuningOutcome {
        val chosen = decodeSweep.chosen
        val comparable = evidence.count { it.phase == "decode" && it.accepted } >= TuningPolicy.MINIMUM_CANDIDATES
        val applied = if (chosen != null && comparable && TuningSanity.decodeProblem(evidence, chosen, currentDecode, weightBytes) == null) {
            pick("decode", decodeSweep, currentDecode)
        } else currentDecode
        host.setThreads(applied, currentBatch)
        return TuningOutcome(TuningState.KEPT, applied, currentBatch, evidence.toList(), reason, benches, runMillis)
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
    private fun sweep(phase: String, candidates: List<Int>, configure: (Int) -> Pair<Int, Int>,
                      score: (DoubleArray) -> Double): PhaseSweep {
        val phaseEvidence = mutableListOf<CandidateEvidence>()
        var stop: String? = null
        for (candidate in candidates) {
            val (decode, batch) = configure(candidate)
            host.setThreads(decode, batch)
            val scores = mutableListOf<Double>()
            coolWaitedMillis = 0L
            for (run in 0 until TuningPolicy.WARMUP_RUNS + TuningPolicy.MEASURED_RUNS) {
                // Every run starts on a cool CPU: a burst heats the sensor by 25-30 degrees, so the next run must not inherit it.
                halt = gate() ?: coolDown()
                if (halt != null) break
                val benchStart = clock()
                val sample = host.bench(TuningPolicy.PROMPT_TOKENS, TuningPolicy.DECODE_TOKENS)
                benches++
                runMillis += clock() - benchStart
                // An interrupted run has no timing: it is not scored, and the sweep yields at once.
                if (sample.isEmpty()) { halt = Gate.YIELDED; break }
                // The absolute limits and the end level are checked on the reading after the run: a run ended under throttling is not scored.
                if (thermalStopAfterRun()) { halt = Gate.THERMAL; break }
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

    private fun aborted() = halt == Gate.YIELDED || halt == Gate.THERMAL || halt == Gate.PRESSURE

    private fun measured(phase: String, threads: Int) = evidence.any { it.phase == phase && it.accepted && it.threads == threads }

    private fun gate(): Gate? = when {
        yielding() -> Gate.YIELDED
        thermalStop() -> Gate.THERMAL
        host.memoryPressure() -> Gate.PRESSURE
        runMillis >= TuningPolicy.BUDGET_MILLIS -> Gate.BUDGET
        else -> null
    }

    /** Stops on an absolute thermal limit (status, headroom, cap) before a run. */
    private fun thermalStop(): Boolean {
        thermalReason = TuningThermal.limitReason(host.thermal()) ?: return false
        return true
    }

    /** Stops when a finished run ends past a thermal limit (see [TuningThermal.runLimitReason]). */
    private fun thermalStopAfterRun(): Boolean {
        thermalReason = TuningThermal.runLimitReason(host.thermal()) ?: return false
        return true
    }

    /**
     * Waits while the CPU is above [TuningThermal.START_LIMIT_C], in poll-sized steps. The wait of a candidate is capped at
     * [TuningThermal.COOL_WAIT_MILLIS] in total; an elapsed cap ends the sweep as KEPT. An unusable reading never waits.
     */
    private fun coolDown(): Gate? {
        while (true) {
            val celsius = TuningThermal.aboveStartLimit(host.thermalFresh().cpuCelsius) ?: return null
            if (yielding()) return Gate.YIELDED
            if (coolWaitedMillis >= TuningThermal.COOL_WAIT_MILLIS) { thermalReason = "cooldown-timeout"; return Gate.THERMAL }
            host.coolDown(celsius, TuningThermal.START_LIMIT_C, TuningThermal.POLL_MILLIS)
            coolWaitedMillis += TuningThermal.POLL_MILLIS
        }
    }

    private fun tokensPerSecond(tokens: Double, millis: Double): Double = tokens / (millis / 1000.0)
}
