package nodellm.gateway

import nodellm.core.*
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Real JobEngine with a fake backend: sweeps run on the worker and must yield to queued work without holding the engine lock. */
private class QueueBackend(private val onBench: () -> Unit) : InferenceBackend, TuningHost {
    override val models = listOf(ModelCapabilities("fixture", true))
    override fun generate(model: String, messages: List<ChatMessage>, parameters: GenerationParameters,
                          cancelled: () -> Boolean, onText: (String) -> Unit) = GenerationOutcome(FinishReason.STOP, 1, 1)
    override fun close() {}
    // Three decode threads are clearly faster than the default, so a completed sweep has a real, plausible winner.
    private var decodeThreads = 4
    override fun setThreads(decode: Int, batch: Int) { decodeThreads = decode }
    private var benchRuns = 0
    override fun bench(promptTokens: Int, decodeTokens: Int): DoubleArray {
        benchCalls++; onBench(); Thread.sleep(5)
        // Distinct times per run, as real timings are; identical samples are rejected by the sanity rule.
        val jitter = (1.0 + 0.002 * (++benchRuns % 3)) * if (decodeThreads == 3) 0.7 else 1.0
        return doubleArrayOf(10.0 * jitter, promptTokens.toDouble(), 10.0 * jitter, decodeTokens.toDouble())
    }
    override fun thermal() = ThermalReading(0, Double.NaN, null)
    override fun coolDown(cpuCelsius: Double, limitCelsius: Double, millis: Long) = error("the queue fixture never runs hot")
}

private var benchCalls = 0

fun main() {
    val master = Identity("master", "native-master", Role.MASTER, Scopes.user)
    val client = Identity("client", "two", Role.USER, setOf("inference:submit"))
    val request = GenerationRequest.parse("""{"prompt":"fixture"}""".toByteArray())
    val directory = Files.createTempDirectory("tuning-queue").toFile()
    val cache = TuningCache(directory)
    val submittedDuringSweep = AtomicReference<Job?>()
    val clientQueued = CountDownLatch(1)
    lateinit var engine: JobEngine
    var first = true
    val backend = QueueBackend {
        if (first) {
            first = false
            // A master submission from another thread must return while the sweep holds the worker slot.
            val thread = Thread { submittedDuringSweep.set(engine.submit(master, request)) }
            thread.start(); thread.join(2_000)
            check(!thread.isAlive && submittedDuringSweep.get() != null) { "submission blocked by the sweep" }
            engine.submit(client, request)
            clientQueued.countDown()
        }
    }
    engine = JobEngine(PriorityScheduler(QueuePolicy()), backend)
    try {
        val runner = TuningRunner(engine, master, { it as TuningHost }, { CpuTopology(listOf(CpuCluster(null, listOf(0, 1, 2, 3))), 4, true) }, cache)
        val key = "a".repeat(64)
        val outcome = runner.attempt(key, 4, 4, 0L)
        check(clientQueued.await(5, TimeUnit.SECONDS))
        check(outcome.state == TuningState.KEPT && outcome.stopReason == "yielded") { "queued work yields the sweep: $outcome" }
        check(cache.get(key) == null) { "a yielded sweep stores nothing" }
        val retried = runner.untilIdle(key, 4, 4, weightBytes = 0L, attempts = 2)
        check(retried.state == TuningState.TUNED && cache.get(key)?.decode != null) { "idle queue completes the sweep: $retried" }
        // The model was switched during the sweep: the measurement is discarded, nothing is stored under the old key.
        val other = "b".repeat(64)
        val switched = runner.untilIdle(other, 4, 4, weightBytes = 0L, attempts = 2, loadedKey = { "c".repeat(64) })
        check(switched.state == TuningState.KEPT && switched.stopReason == TuningGate.MODEL_CHANGED && cache.get(other) == null) {
            "a result measured for a replaced model must be discarded: $switched"
        }
        // The engine instance changed while the control job waited (reload with a reused handle): nothing is measured at all.
        val benchesBefore = benchCalls
        val stale = runner.attempt("d".repeat(64), 4, 4, 0L, verify = { throw IllegalStateException(TuningGate.MODEL_CHANGED) })
        check(stale.stopReason == TuningGate.MODEL_CHANGED && benchCalls == benchesBefore && cache.get("d".repeat(64)) == null) { "stale stamp must not bench: $stale" }
    } finally {
        engine.close()
        directory.deleteRecursively()
    }
    println("TuningQueueChecks passed")
}
