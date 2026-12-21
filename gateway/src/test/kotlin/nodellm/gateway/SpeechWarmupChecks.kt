package nodellm.gateway

import nodellm.core.*
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Speech warm-up (docs/speech.md, "Warm-up"): the first transcription of a voice flow must not be the first run of the engine.
 * Checks: warm loads and exercises once (idempotent), is no queue job, yields to real work and aborts when one is queued, is gated by the
 * platform veto and throttled, is released by the idle timer and by a memory trim, and the trace line separates loadMs from whisperMs.
 * Background work runs on the caller's thread or on a latch-held thread, so nothing here sleeps.
 */
fun main() {
    val master = Identity("master", "native", Role.MASTER, Scopes.user)
    warmLoadsAndExercisesOnce()
    warmIsNotAQueueJob()
    warmSkippedWhileATranscriptionIsOutstanding()
    transcriptionQueuedDuringWarmAbortsIt()
    vetoAndThrottle()
    idleTimerAndTrimRelease()
    trimKeepsPinnedAndBusyEngines()
    failedWarmDoesNotBreakTranscription(master)
    traceSeparatesLoadFromWhisper(master)
    println("Speech warm-up checks passed: load and exercise once, idempotent, no queue job, yields to real work, abort, veto, throttle, idle release, trim, loadMs in the trace")
}

private class WarmEngine(private val rig: WarmRig) : SpeechToText {
    override val loaded = SpeechModelInfo("fake", "/models/ggml-fake.bin", true)
    @Volatile var warms = 0
    @Volatile var cancels = 0
    @Volatile var closes = 0
    override fun transcribe(pcm: FloatArray, sampleRate: Int, language: String?, translate: Boolean) = Transcription("ok", "en", 1, 1)
    override fun warm(): Boolean {
        warms++
        rig.warmGate?.let { gate -> rig.warmStarted.countDown(); gate.await(10, TimeUnit.SECONDS) }
        if (rig.failWarm) throw IllegalStateException("warm boom")
        return !rig.cancelledWarm
    }
    override fun cancel() { cancels++; if (rig.cancelEndsWarm) rig.cancelledWarm = true; rig.warmGate?.countDown() }
    override fun close() { closes++ }
}

private class WarmTasks : DelayedTasks {
    private val entries = ArrayList<() -> Unit>()
    override fun after(delayMillis: Long, task: () -> Unit): () -> Unit { entries += task; return { entries.remove(task) } }
    fun pending() = entries.size
    fun fire() { entries.toList().also { entries.clear() }.forEach { it() } }
}

private class WarmRig(allowed: () -> Boolean = { true }, keep: () -> Boolean = { false }, val synchronous: Boolean = true) {
    val tasks = WarmTasks()
    val created = CopyOnWriteArrayList<WarmEngine>()
    val logs = CopyOnWriteArrayList<String>()
    val spawned = AtomicInteger()
    val threads = CopyOnWriteArrayList<Thread>()
    @Volatile var now = 0L
    @Volatile var warmGate: CountDownLatch? = null
    @Volatile var warmStarted = CountDownLatch(1)
    @Volatile var failWarm = false
    @Volatile var cancelledWarm = false
    @Volatile var cancelEndsWarm = false
    val holder = SpeechEngineHolder({ null }, { "/models/ggml-fake.bin" }, { true }, { WarmEngine(this).also { created += it } }, tasks,
        SPEECH_IDLE_UNLOAD_MILLIS, keep, { false }, allowed,
        { work -> spawned.incrementAndGet(); if (synchronous) work() else threads += Thread(work).also { it.start() } }, { now }, { logs += it })
    val jobs = JobEngine(PriorityScheduler(QueuePolicy()), null)
    val service = SpeechService(jobs, holder)
    val engine: WarmEngine get() = created.last()
    fun close() { jobs.close(); holder.close(); threads.forEach { it.join(10_000) } }
}

private inline fun withRig(noinline allowed: () -> Boolean = { true }, noinline keep: () -> Boolean = { false }, synchronous: Boolean = true, block: (WarmRig) -> Unit) {
    val rig = WarmRig(allowed, keep, synchronous)
    try { block(rig) } finally { rig.close() }
}

/** The warm-up loads the model and runs it once; a second request while the engine stays loaded does nothing; Status sees it loaded. */
private fun warmLoadsAndExercisesOnce() = withRig { rig ->
    check(rig.holder.warm() == SpeechWarmResult.STARTED) { "first warm starts" }
    check(rig.created.size == 1 && rig.engine.warms == 1) { "loaded and exercised once" }
    check(rig.holder.residency().state == SpeechModelState.LOADED) { "the warmed engine is resident" }
    check(rig.holder.warm() == SpeechWarmResult.READY) { "a warmed engine is ready, no second run" }
    rig.now += SPEECH_WARM_MIN_INTERVAL_MILLIS * 10
    check(rig.holder.warm() == SpeechWarmResult.READY && rig.engine.warms == 1 && rig.spawned.get() == 1) { "idempotent, even after the throttle window" }
    check(rig.tasks.pending() == 1) { "the idle timer is armed after the warm-up (no pin was taken)" }
    check(rig.logs.any { it.startsWith("stt warm-up done loadMs=") && it.contains("warmMs=") }) { "warm-up log with separate load and warm times: ${rig.logs}" }
    check(rig.logs.any { it.startsWith("stt model loaded loadMs=") }) { "load log: ${rig.logs}" }
}

/** The warm-up is not a job: the global queue never sees it, so it cannot delay or reorder anyone's request. */
private fun warmIsNotAQueueJob() = withRig(synchronous = false) { rig ->
    rig.warmGate = CountDownLatch(1)
    check(rig.holder.warm() == SpeechWarmResult.STARTED)
    check(rig.warmStarted.await(10, TimeUnit.SECONDS)) { "warm-up runs on its own thread" }
    check(rig.jobs.idle()) { "the queue is empty while the engine warms" }
    check(rig.holder.warm() == SpeechWarmResult.WARMING) { "a second request while warming only reports it" }
    rig.warmGate!!.countDown()
    waitFor("warm-up finished") { rig.logs.any { it.startsWith("stt warm-up done") } }
    check(rig.engine.warms == 1) { "one warm-up" }
}

/** With a transcription queued or running the warm-up does not start; the transcription loads the engine itself. */
private fun warmSkippedWhileATranscriptionIsOutstanding() = withRig { rig ->
    rig.holder.transcriptionQueued()
    check(rig.holder.warm() == SpeechWarmResult.SKIPPED && rig.created.isEmpty() && rig.spawned.get() == 0) { "skipped, nothing loaded" }
    rig.holder.transcriptionSettled()
    check(rig.holder.warm() == SpeechWarmResult.STARTED) { "starts once the node is free" }
}

/** A transcription queued while the warm-up runs cancels it and is not blocked by it; the half-warmed engine is not marked warm. */
private fun transcriptionQueuedDuringWarmAbortsIt() = withRig(synchronous = false) { rig ->
    rig.warmGate = CountDownLatch(1)
    rig.cancelEndsWarm = true
    check(rig.holder.warm() == SpeechWarmResult.STARTED)
    check(rig.warmStarted.await(10, TimeUnit.SECONDS))
    rig.holder.transcriptionQueued()
    waitFor("warm-up cancelled") { rig.logs.any { it.startsWith("stt warm-up cancelled") } }
    check(rig.engine.cancels >= 1) { "the engine was told to stop" }
    rig.holder.transcriptionSettled()
    rig.threads.forEach { it.join(10_000) }
    rig.now += SPEECH_WARM_MIN_INTERVAL_MILLIS
    rig.warmGate = null; rig.cancelledWarm = false; rig.cancelEndsWarm = false
    check(rig.holder.warm() == SpeechWarmResult.STARTED) { "an aborted warm-up left the engine unwarmed, so it can warm again" }
    rig.threads.forEach { it.join(10_000) }
    waitFor("second warm-up") { rig.engine.warms == 2 && rig.logs.count { it.startsWith("stt warm-up done") } == 1 }
}

/** The platform veto (language model busy, RAM short) and the throttle both stop a warm-up before it loads anything. */
private fun vetoAndThrottle() {
    var allowed = false
    withRig(allowed = { allowed }) { rig ->
        check(rig.holder.warm() == SpeechWarmResult.SKIPPED && rig.created.isEmpty()) { "vetoed: nothing loaded" }
        allowed = true
        check(rig.holder.warm() == SpeechWarmResult.STARTED) { "a veto does not start the throttle clock" }
        rig.tasks.fire()
        check(!rig.holder.residency().loaded && rig.engine.closes == 1) { "idle unload releases the warmed engine" }
        check(rig.logs.contains("stt model unloaded reason=idle")) { "idle unload trace: ${rig.logs}" }
        check(rig.holder.warm() == SpeechWarmResult.THROTTLED && rig.created.size == 1) { "asked again too soon: throttled, no reload" }
        rig.now += SPEECH_WARM_MIN_INTERVAL_MILLIS
        check(rig.holder.warm() == SpeechWarmResult.STARTED && rig.created.size == 2 && rig.engine.warms == 1) { "after the interval a fresh engine is warmed" }
    }
    val rig = SpeechEngineHolder({ null }, { null }, { false })
    check(rig.warm() == SpeechWarmResult.UNAVAILABLE) { "no model, nothing to warm" }
    rig.close()
    check(SpeechEngineHolder({ "no lib" }, { "/m" }, { true }).warm() == SpeechWarmResult.UNAVAILABLE) { "no library, nothing to warm" }
}

/** A warmed engine goes away with the idle timer, and a memory trim unloads it at once when nothing uses it. */
private fun idleTimerAndTrimRelease() = withRig(keep = { true }) { rig ->
    check(rig.holder.warm() == SpeechWarmResult.STARTED && rig.tasks.pending() == 0) { "keep-loaded: no idle timer" }
    check(rig.holder.trim() && rig.engine.closes == 1 && !rig.holder.residency().loaded) { "trim unloads even a kept-loaded, unused engine" }
    check(rig.logs.contains("stt model unloaded reason=trim")) { "trim unload trace: ${rig.logs}" }
    check(!rig.holder.trim()) { "nothing left to trim" }
    check(rig.logs.count { it.startsWith("stt model unloaded") } == 1) { "no trace when nothing was loaded: ${rig.logs}" }
    rig.now += SPEECH_WARM_MIN_INTERVAL_MILLIS
    check(rig.holder.warm() == SpeechWarmResult.STARTED && rig.created.size == 2) { "a later warm-up reloads" }
}

/** A trim never takes the engine from a pinned voice session or an outstanding transcription. */
private fun trimKeepsPinnedAndBusyEngines() = withRig { rig ->
    rig.holder.warm()
    val pin = rig.holder.pin()
    check(!rig.holder.trim() && rig.holder.residency().loaded) { "pinned: kept" }
    pin.close()
    rig.holder.transcriptionQueued()
    check(!rig.holder.trim() && rig.holder.residency().loaded) { "outstanding transcription: kept" }
    rig.holder.transcriptionSettled()
    check(rig.holder.trim() && !rig.holder.residency().loaded) { "free: released" }
}

/** A failing warm-up is logged, never thrown at the caller, and a transcription afterwards still works. */
private fun failedWarmDoesNotBreakTranscription(master: Identity) = withRig { rig ->
    rig.failWarm = true
    check(rig.holder.warm() == SpeechWarmResult.STARTED)
    check(rig.logs.any { it.startsWith("stt warm-up failed:") && it.contains("warm boom") }) { "failure logged: ${rig.logs}" }
    check(rig.holder.warm() == SpeechWarmResult.THROTTLED) { "a failed warm-up is not retried in a loop" }
    rig.failWarm = false
    check(rig.service.submit(master, utterance(1f)).await(10_000) is SpeechOutcome.Done) { "transcription works after a failed warm-up" }
    check(rig.created.size == 1) { "the engine loaded by the warm-up was reused" }
}

/** The per-job trace names the model load apart from the engine time: a cold first job reads loadMs=3000, whisperMs unchanged. */
private fun traceSeparatesLoadFromWhisper(master: Identity) {
    val lines = CopyOnWriteArrayList<String>()
    var tick = 0L
    val slowLoad = SpeechEngineHolder({ null }, { "/m/ggml-fake.bin" }, { true }, { tick += 2_500_000_000L; FakeSpeech { _, _ -> Transcription("hi", "en", 2000, 400) } })
    JobEngine(PriorityScheduler(QueuePolicy()), null).use { jobs ->
        val service = SpeechService(jobs, slowLoad, trace = { lines += it }, clock = { tick })
        check(service.submit(master, DecodedAudio(FloatArray(32_000), 16_000), "it").await(10_000) is SpeechOutcome.Done)
        check(service.submit(master, DecodedAudio(FloatArray(32_000), 16_000), "it").await(10_000) is SpeechOutcome.Done)
    }
    slowLoad.close()
    check(lines.size == 2 && lines[0].contains("loadMs=2500 ") && lines[0].contains("whisperMs=400") && lines[1].contains("loadMs=0 ")) { "trace: $lines" }
}
