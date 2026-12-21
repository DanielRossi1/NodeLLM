package nodellm.gateway

import nodellm.core.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * A fake prefix warm-up decodes in batches and polls the production stop rule at each batch edge, with the queue signal the
 * phone uses (PrefixWarmup.interactiveBusy). A master job, speech or chat alike, entering the real global queue stops it at
 * the next edge; with an idle queue it completes.
 */
private class FakeWarmup(private val jobs: JobEngine, private val totalBatches: Int) {
    @Volatile var batches = 0; @Volatile var stopped: String? = null
    fun run(onBatch: (Int) -> Unit = {}) {
        while (batches < totalBatches) {
            stopped = PrefixWarmupPolicy.stopReason(0, modelChanged = false, switching = false,
                requested = PrefixWarmupPolicy.interactiveBusy(backendWaiting = false, queueIdle = jobs.idle()))
            if (stopped != null) return
            batches++; onBatch(batches); Thread.sleep(2)
        }
    }
}

fun main() {
    val master = Identity("master", "native", Role.MASTER, Scopes.user)
    check(PrefixWarmupPolicy.interactiveBusy(true, true) && PrefixWarmupPolicy.interactiveBusy(false, false) && !PrefixWarmupPolicy.interactiveBusy(false, true))

    // Idle queue: the warm-up runs to the end.
    JobEngine(PriorityScheduler(QueuePolicy()), null).use { jobs ->
        val idle = FakeWarmup(jobs, 20); idle.run()
        check(idle.batches == 20 && idle.stopped == null) { "an idle queue lets the warm-up finish" }
    }

    // A master job arrives mid warm-up: it is queued or running at the next edge, so the warm-up stops within one batch.
    JobEngine(PriorityScheduler(QueuePolicy()), null).use { jobs ->
        val release = CountDownLatch(1)
        val warm = FakeWarmup(jobs, 1000)
        warm.run { batch ->
            if (batch == 5) jobs.submitNative(master, Endpoints.AUDIO_TRANSCRIPTIONS, NativeWork({ _ -> release.await(10, TimeUnit.SECONDS); true }))
        }
        check(warm.stopped == "request-queued" && warm.batches == 5) { "the master job stops the warm-up at the next batch edge: ${warm.batches} ${warm.stopped}" }
        release.countDown()
        val deadline = System.nanoTime() + 10_000_000_000L
        while (!jobs.idle() && System.nanoTime() < deadline) Thread.sleep(5)
        check(jobs.idle()) { "the queue drains" }
        val resumed = FakeWarmup(jobs, 3); resumed.run()
        check(resumed.batches == 3 && resumed.stopped == null) { "the warm-up may run again once the queue is idle" }
    }

    // An open microphone stops the warm-up at the next edge; after the release it stays busy for the settle delay, then resumes.
    var micOpen = false; var now = 0L
    val settle = MicrophoneSettle({ micOpen }, settleMillis = 1000, clock = { now })
    check(!settle.busy() && !MicrophoneSettle(InteractiveSignals.NONE).busy()) { "no microphone, no yield" }
    var batches = 0; var stopped: String? = null
    JobEngine(PriorityScheduler(QueuePolicy()), null).use { jobs ->
        fun step() { stopped = PrefixWarmupPolicy.stopReason(0, false, false,
            requested = PrefixWarmupPolicy.interactiveBusy(false, jobs.idle()), microphoneOpen = settle.busy()); if (stopped == null) batches++ }
        step(); step(); micOpen = true; step()
        check(batches == 2 && stopped == PrefixWarmupPolicy.MICROPHONE_OPEN) { "an open microphone stops the warm-up: $batches $stopped" }
        micOpen = false; now = 500; step()
        check(stopped == PrefixWarmupPolicy.MICROPHONE_OPEN) { "still settling right after the release" }
        now = 1600; step()
        check(stopped == null && batches == 3) { "released, settled and idle: the warm-up resumes" }
    }
    println("Warm-up yield checks passed: idle completes, master queue job stops it at a batch edge, resumes when idle, microphone stops and resumes after settle")
}
