package nodellm.android

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Regressions for the image engine's native lifetime and GPU selection (NativeHandleLease, DiffusionGpuProbe).
 * Lease: a model switch while a generation runs must not free the context under it, and later calls see no model.
 * Probe: never two contexts resident, a failed GPU load is not a persistent refusal, warm-up precedes timing.
 */
fun main() {
    val failures = mutableListOf<String>()
    fun expect(ok: Boolean, message: String) { if (!ok) failures += message }
    leaseChecks(::expect)
    probeChecks(::expect)
    check(failures.isEmpty()) { "Diffusion lifetime checks failed:\n" + failures.joinToString("\n") }
    println("DiffusionLifetimeChecks passed")
}

private fun leaseChecks(expect: (Boolean, String) -> Unit) {
    val freed = mutableListOf<Long>()
    val cancelled = mutableListOf<Long>()
    val lease = NativeHandleLease(cancelNative = { cancelled += it }, freeNative = { freed += it })
    lease.open(7L)
    val entered = CountDownLatch(1); val finish = CountDownLatch(1)
    var seenInside = 0L
    val worker = Thread { lease.use { handle -> seenInside = handle; entered.countDown(); finish.await(5, TimeUnit.SECONDS) } }
    worker.start()
    expect(entered.await(5, TimeUnit.SECONDS), "generation did not start")
    val retirer = Thread { lease.retire() }
    retirer.start()
    retirer.join(200)
    expect(cancelled == listOf(7L), "retire must interrupt the running generation, got $cancelled")
    expect(freed.isEmpty(), "retire freed the context while a generation was still inside it")
    finish.countDown()
    worker.join(5000); retirer.join(5000)
    expect(seenInside == 7L, "the generation must run on the live handle")
    expect(freed == listOf(7L), "the handle must be freed exactly once after the generation returns, got $freed")
    expect(!lease.isOpen, "a retired lease must report no open model")
    val later = runCatching { lease.use { it } }.exceptionOrNull()
    expect(later is IllegalStateException, "a generation after retire must fail with no model loaded")
    lease.cancel()
    expect(cancelled == listOf(7L), "cancel after retire must not reach a freed handle")
    lease.open(9L)
    expect(lease.use { it } == 9L, "a new model must open after retire")
    lease.retire()
    expect(freed == listOf(7L, 9L), "the second model must be freed on retire, got $freed")
}

private fun probeChecks(expect: (Boolean, String) -> Unit) {
    val cpuImage = ByteArray(12) { 40 }
    val gpuImage = ByteArray(12) { 41 }
    data class Outcome(val handle: Long, val backend: String, val loads: List<String>, val writes: List<Boolean>, val cleared: Int, val maxLive: Int, val trials: Int)
    val gpuName = "OpenCL device"
    fun run(gpuCost: Long, cpuCost: Long = 5, gpuImageUsed: ByteArray = gpuImage, gpuLoadFails: Boolean = false,
            failTrial: String? = null): Outcome {
        var clock = 0L; var next = 100L
        val backendOf = mutableMapOf<Long, String>(); val live = mutableSetOf<Long>()
        val loads = mutableListOf<String>(); val writes = mutableListOf<Boolean>(); var cleared = 0
        var maxLive = 0; var trials = 0
        val probe = DiffusionGpuProbe(
            load = { backend ->
                loads += backend
                if (backend == gpuName && gpuLoadFails) error("GPU memory exhausted")
                val handle = next++; backendOf[handle] = backend; live += handle; maxLive = maxOf(maxLive, live.size); handle
            },
            free = { live -= it },
            trial = { handle ->
                trials++
                val backend = backendOf.getValue(handle)
                if (failTrial == (if (backend == gpuName) "gpu" else "cpu")) error("trial failed on $backend")
                clock += if (backend == gpuName) gpuCost else cpuCost
                if (backend == gpuName) gpuImageUsed else cpuImage
            },
            writeVerdict = { _, approved -> writes += approved },
            clearVerdict = { cleared++ },
            nanoTime = { clock },
        )
        val handle = probe.select("OpenCL device")
        return Outcome(handle, backendOf.getValue(handle), loads, writes, cleared, maxLive, trials)
    }

    val approved = run(gpuCost = 1)
    expect(approved.backend == gpuName && approved.writes == listOf(false, true), "same-seed agreement and speed approve the GPU: $approved")
    expect(approved.maxLive == 1, "the probe must never hold two contexts (max live ${approved.maxLive})")
    expect(approved.trials == 4, "each context gets one warm-up and one timed run (trials ${approved.trials})")

    val mismatch = run(gpuCost = 1, gpuImageUsed = ByteArray(12) { 200.toByte() })
    expect(mismatch.backend == "cpu" && mismatch.writes == listOf(false, false), "a disagreeing GPU image is refused: $mismatch")
    expect(mismatch.maxLive == 1, "refusal still keeps one context resident (max live ${mismatch.maxLive})")

    val slower = run(gpuCost = 9, cpuCost = 5)
    expect(slower.backend == "cpu" && slower.writes == listOf(false, false), "a slower GPU is refused: $slower")

    val gpuLoadError = run(gpuCost = 1, gpuLoadFails = true)
    expect(gpuLoadError.backend == "cpu" && gpuLoadError.cleared == 1 && gpuLoadError.writes == listOf(false),
        "a failed GPU load must clear its pending refusal, not keep the GPU disabled: $gpuLoadError")

    val gpuTrialError = run(gpuCost = 1, failTrial = "gpu")
    expect(gpuTrialError.backend == "cpu" && gpuTrialError.writes == listOf(false, false), "a failing GPU trial is refused: $gpuTrialError")

    val cpuTrialError = run(gpuCost = 1, failTrial = "cpu")
    expect(cpuTrialError.backend == "cpu" && cpuTrialError.loads == listOf("cpu") && cpuTrialError.writes.isEmpty(),
        "a failing CPU trial keeps the CPU and skips the GPU verdict: $cpuTrialError")
}
