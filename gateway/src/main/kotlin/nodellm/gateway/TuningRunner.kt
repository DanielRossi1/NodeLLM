package nodellm.gateway

import nodellm.core.*

/**
 * Runs [AutoTuner] as a control job on the inference worker. It starts only when the queue is idle and yields to any job
 * that arrives during a measurement; the master's chat is never held behind a sweep.
 */
class TuningRunner(private val engine: JobEngine, private val identity: Identity, private val hostOf: (InferenceBackend) -> TuningHost,
                   private val topology: () -> CpuTopology, private val cache: TuningCache,
                   private val clock: () -> Long = { System.currentTimeMillis() }, private val pause: (Long) -> Unit = { Thread.sleep(it) }) {

    /**
     * One measurement through the queue; a stored result is written only when the tuner completed and [loadedKey] still names
     * the model the measurement started with. Otherwise the result is discarded with [TuningGate.MODEL_CHANGED].
     * [verify] runs first inside the control task, under the queue's exclusivity: it throws when the engine instance changed
     * while the job waited (a reload can reuse the handle address), so no thread count or benchmark touches a new engine.
     */
    fun attempt(key: String, decode: Int, batch: Int, weightBytes: Long, loadedKey: () -> String? = { key }, verify: () -> Unit = {}): TuningOutcome =
        engine.control(identity, Endpoints.CHAT, TIMEOUT_MILLIS) { backend ->
            if (runCatching(verify).isFailure) return@control TuningOutcome(TuningState.KEPT, decode, batch, emptyList(), TuningGate.MODEL_CHANGED)
            val outcome = AutoTuner(hostOf(backend), topology(), decode, batch, yielding = engine::waiting, weightBytes = weightBytes).run()
            when {
                outcome.state != TuningState.TUNED -> outcome
                TuningGate.mayStore(key, loadedKey()) -> {
                    cache.put(TuningEntry(TuningCache.SCHEMA, key, outcome.decode, outcome.batch, clock(), outcome.evidence, outcome.stopReason))
                    outcome
                }
                else -> TuningOutcome(TuningState.KEPT, outcome.decode, outcome.batch, emptyList(), TuningGate.MODEL_CHANGED)
            }
        }

    /** Waits for an idle queue, then measures. A yield (work arrived meanwhile) retries after [RETRY_MILLIS], at most [attempts] times. */
    fun untilIdle(key: String, decode: Int, batch: Int, weightBytes: Long, attempts: Int = MAX_ATTEMPTS, loadedKey: () -> String? = { key }, verify: () -> Unit = {}): TuningOutcome {
        repeat(attempts) { index ->
            while (!engine.idle()) pause(IDLE_POLL_MILLIS)
            val outcome = attempt(key, decode, batch, weightBytes, loadedKey, verify)
            if (outcome.stopReason != YIELDED) return outcome
            if (index + 1 < attempts) pause(RETRY_MILLIS)
        }
        return TuningOutcome(TuningState.KEPT, decode, batch, emptyList(), YIELDED)
    }

    companion object {
        const val YIELDED = "yielded"
        const val MAX_ATTEMPTS = 20
        const val IDLE_POLL_MILLIS = 1_000L
        const val RETRY_MILLIS = 5_000L
        /** Longer than the whole budget plus one run, so the control call never times out during a sweep. */
        const val TIMEOUT_MILLIS = TuningPolicy.BUDGET_MILLIS + 60_000L
    }
}
