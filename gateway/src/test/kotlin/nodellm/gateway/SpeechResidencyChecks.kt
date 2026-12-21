package nodellm.gateway

import nodellm.core.*
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Speech engine residency: idle unload after the timeout, no unload while a transcription is queued or running, counted pins
 * held by hands-free sessions, a transparent reload after an unload, and the residency states Status and planning read.
 * The idle timer is a manual scheduler, so no check sleeps for five minutes.
 */
fun main() {
    val master = Identity("master", "native", Role.MASTER, Scopes.user)
    val keys = KeyRegistry()
    val a = keys.authenticate(keys.issue(master, Channel.NATIVE, "client-a", Scopes.user).secret)!!
    check(SPEECH_IDLE_UNLOAD_MILLIS == 5L * 60L * 1000L) { "the idle timeout is five minutes" }

    idleUnloadAfterTimeout(a)
    timerRestartsWithEachTranscription(a)
    noUnloadWhileRunningOrQueued(a)
    cancelledQueuedJobReleasesItsCount(a)
    pinsAreCounted(a)
    reloadAfterUnload(a)
    handsFreeSessionsPin(a)
    noModelSelectedIsNone()
    keepLoadedSkipsIdleUnload(a)
    keepLoadedFollowsTheDecisionAtEachArm(a)
    removalReleasesTheEngine(a)
    println("Speech residency checks passed: idle unload, no unload while running or queued, counted pins, hands-free pins, reload after unload, residency states, keep-loaded decision, release before removal")
}

/** Manual scheduler: [advance] moves the clock and runs the tasks that came due, in order. */
private class ResidencyTasks : DelayedTasks {
    private class Entry(val due: Long, val task: () -> Unit)
    private var now = 0L
    private val entries = ArrayList<Entry>()
    override fun after(delayMillis: Long, task: () -> Unit): () -> Unit {
        val entry = Entry(now + delayMillis, task)
        entries += entry
        return { entries.remove(entry) }
    }
    fun pending(): Int = entries.size
    fun advance(millis: Long) {
        now += millis
        while (true) {
            val due = entries.filter { it.due <= now }.minByOrNull { it.due } ?: break
            entries.remove(due)
            due.task()
        }
    }
}

/** An engine that counts loads and closes; a transcription waits on [gate] when one is set, so a check can hold it running. */
private class ResidencyEngine(private val rig: ResidencyRig) : SpeechToText {
    override val loaded = SpeechModelInfo("fake", "/models/ggml-fake.bin", true)
    @Volatile var closes = 0
    override fun transcribe(pcm: FloatArray, sampleRate: Int, language: String?, translate: Boolean): Transcription {
        rig.started.incrementAndGet()
        rig.gate?.await(10, TimeUnit.SECONDS)
        return Transcription("ok", "en", 1, 1)
    }
    override fun cancel() {}
    override fun close() { closes++ }
}

private class ResidencyRig(hasModel: Boolean = true, keep: () -> Boolean = { false }) {
    val tasks = ResidencyTasks()
    val created = CopyOnWriteArrayList<ResidencyEngine>()
    val started = AtomicInteger()
    @Volatile var gate: CountDownLatch? = null
    val holder = SpeechEngineHolder({ null }, { if (hasModel) "/models/ggml-fake.bin" else null }, { true }, { ResidencyEngine(this).also { created += it } },
        tasks, SPEECH_IDLE_UNLOAD_MILLIS, keepLoaded = keep)
    val jobs = JobEngine(PriorityScheduler(QueuePolicy()), null)
    val service = SpeechService(jobs, holder)
    /** The engine created by the latest load; a fresh one after every unload and reload. */
    val engine: ResidencyEngine get() = created.last()
    fun transcribe(identity: Identity, marker: Float = 1f): SpeechJob = service.submit(identity, utterance(marker))
    fun finish(job: SpeechJob) = check(job.await(10_000) is SpeechOutcome.Done) { "transcription must complete" }
    fun residency() = holder.residency()
    fun close() { jobs.close(); holder.close() }
}

private inline fun withRig(hasModel: Boolean = true, noinline keep: () -> Boolean = { false }, block: (ResidencyRig) -> Unit) {
    val rig = ResidencyRig(hasModel, keep)
    try { block(rig) } finally { rig.close() }
}

private fun loadedAfterOneTranscription(rig: ResidencyRig, identity: Identity) {
    rig.finish(rig.transcribe(identity))
    check(rig.residency().state == SpeechModelState.LOADED && rig.created.size == 1) { "the first transcription loads the engine: ${rig.residency()}" }
}

/** Idle for five minutes with nothing queued or pinned: the engine is closed, exactly at the timeout, not before. */
private fun idleUnloadAfterTimeout(identity: Identity) = withRig { rig ->
    loadedAfterOneTranscription(rig, identity)
    check(rig.tasks.pending() == 1) { "the idle timer is armed after the transcription" }
    rig.tasks.advance(SPEECH_IDLE_UNLOAD_MILLIS - 1)
    check(rig.engine.closes == 0 && rig.residency().loaded) { "not unloaded one millisecond early" }
    rig.tasks.advance(1)
    check(rig.engine.closes == 1 && !rig.residency().loaded) { "unloaded at the timeout" }
    check(rig.residency().state == SpeechModelState.ON_DEMAND) { "unloaded and unpinned is on demand: ${rig.residency()}" }
}

/** A keep-loaded decision (Automatic fits, or Always) never arms the idle unload: the engine stays after a long silence. */
private fun keepLoadedSkipsIdleUnload(identity: Identity) = withRig(keep = { true }) { rig ->
    loadedAfterOneTranscription(rig, identity)
    check(rig.tasks.pending() == 0) { "no idle timer is armed while the decision keeps the model loaded" }
    rig.tasks.advance(SPEECH_IDLE_UNLOAD_MILLIS * 4)
    check(rig.engine.closes == 0 && rig.residency().state == SpeechModelState.LOADED) { "kept loaded after silence: ${rig.residency()}" }
}

/** The decision is read when the timer would be armed: a model that stopped fitting is unloaded after the next silence. */
private fun keepLoadedFollowsTheDecisionAtEachArm(identity: Identity) {
    var keep = true
    withRig(keep = { keep }) { rig ->
        loadedAfterOneTranscription(rig, identity)
        keep = false
        rig.finish(rig.transcribe(identity, 2f))
        check(rig.tasks.pending() == 1) { "the timer is armed once the decision no longer keeps the model" }
        rig.tasks.advance(SPEECH_IDLE_UNLOAD_MILLIS)
        check(rig.engine.closes == 1 && !rig.residency().loaded) { "unloaded after five minutes when the decision says no" }
    }
}

/** Each transcription restarts the five-minute clock: a voice-turn burst keeps the engine loaded between turns. */
private fun timerRestartsWithEachTranscription(identity: Identity) = withRig { rig ->
    loadedAfterOneTranscription(rig, identity)
    rig.tasks.advance(4L * 60_000L)
    rig.finish(rig.transcribe(identity, 2f))
    rig.tasks.advance(4L * 60_000L)
    check(rig.engine.closes == 0) { "four minutes after the last transcription is still loaded" }
    rig.tasks.advance(60_000L)
    check(rig.engine.closes == 1) { "five minutes after the last transcription it is unloaded" }
}

/** A running and a queued transcription hold the engine: the timer is off while they exist, and the clock starts after the last one. */
private fun noUnloadWhileRunningOrQueued(identity: Identity) = withRig { rig ->
    loadedAfterOneTranscription(rig, identity)
    val blocker = Blocker(rig.jobs, identity)
    rig.gate = CountDownLatch(1)
    val running = rig.transcribe(identity, 3f)
    blocker.release()
    waitFor("running transcription started") { rig.started.get() == 2 }
    rig.tasks.advance(SPEECH_IDLE_UNLOAD_MILLIS * 2)
    check(rig.engine.closes == 0) { "no unload while a transcription runs" }
    val queued = rig.transcribe(identity, 4f)
    check(rig.tasks.pending() == 0) { "a queued transcription disarms the idle timer" }
    rig.tasks.advance(SPEECH_IDLE_UNLOAD_MILLIS * 2)
    check(rig.engine.closes == 0) { "no unload while a transcription is queued behind the running one" }
    rig.gate!!.countDown()
    rig.finish(running); rig.finish(queued)
    check(rig.created.size == 1) { "the queued job used the engine already loaded" }
    rig.tasks.advance(SPEECH_IDLE_UNLOAD_MILLIS - 1)
    check(rig.engine.closes == 0) { "the clock starts when the last transcription settles" }
    rig.tasks.advance(1)
    check(rig.engine.closes == 1) { "unloaded once idle" }
}

/** A queued transcription that is cancelled before it starts releases its count, so the idle unload still happens. */
private fun cancelledQueuedJobReleasesItsCount(identity: Identity) = withRig { rig ->
    loadedAfterOneTranscription(rig, identity)
    val blocker = Blocker(rig.jobs, identity)
    val queued = rig.transcribe(identity, 5f)
    check(rig.tasks.pending() == 0) { "queued: the timer is off" }
    queued.cancel()
    check(queued.await(10_000) == SpeechOutcome.Cancelled)
    check(rig.tasks.pending() == 1) { "the cancelled job released its count and re-armed the timer" }
    blocker.release()
    rig.tasks.advance(SPEECH_IDLE_UNLOAD_MILLIS)
    check(rig.engine.closes == 1) { "unloaded after the cancelled job" }
}

/** Two pins are two holds: the engine stays loaded until both are released; a second close of one handle changes nothing. */
private fun pinsAreCounted(identity: Identity) = withRig { rig ->
    loadedAfterOneTranscription(rig, identity)
    val first = rig.holder.pin()
    val second = rig.holder.pin()
    check(rig.residency().pins == 2 && rig.residency().state == SpeechModelState.LOADED) { "two pins: ${rig.residency()}" }
    check(rig.tasks.pending() == 0) { "a pin disarms the idle timer" }
    rig.tasks.advance(SPEECH_IDLE_UNLOAD_MILLIS * 3)
    check(rig.engine.closes == 0) { "pinned: no idle unload" }
    first.close(); first.close()
    check(rig.residency().pins == 1) { "closing one handle twice releases one pin only: ${rig.residency().pins}" }
    rig.tasks.advance(SPEECH_IDLE_UNLOAD_MILLIS * 3)
    check(rig.engine.closes == 0) { "one pin still holds the engine" }
    second.close()
    check(rig.residency().pins == 0 && rig.tasks.pending() == 1) { "the last pin re-arms the timer" }
    rig.tasks.advance(SPEECH_IDLE_UNLOAD_MILLIS)
    check(rig.engine.closes == 1 && rig.residency().state == SpeechModelState.ON_DEMAND) { "unloaded after the last pin: ${rig.residency()}" }
}

/** After an unload the next transcription loads the model again in its own job; a pin before the load reports pinned. */
private fun reloadAfterUnload(identity: Identity) = withRig { rig ->
    loadedAfterOneTranscription(rig, identity)
    rig.tasks.advance(SPEECH_IDLE_UNLOAD_MILLIS)
    check(rig.created.size == 1 && rig.engine.closes == 1) { "unloaded" }
    val pin = rig.holder.pin()
    check(rig.residency().state == SpeechModelState.PINNED && !rig.residency().loaded) { "pinned before the next load: ${rig.residency()}" }
    rig.finish(rig.transcribe(identity, 6f))
    check(rig.created.size == 2 && rig.created.last().closes == 0) { "the transcription reloaded the model" }
    check(rig.residency().state == SpeechModelState.LOADED && rig.residency().pins == 1) { "loaded and pinned: ${rig.residency()}" }
    pin.close()
    rig.tasks.advance(SPEECH_IDLE_UNLOAD_MILLIS)
    check(rig.created.last().closes == 1) { "the second load is unloaded after the pin is released" }
}

private class ResidencyCapture(var failStart: String? = null) : AudioCapture {
    override fun start(sink: CaptureSink) {
        failStart?.let { throw CaptureUnavailable(it) }
        sink.ready(emptyMap())
    }
    override fun stop() {}
}

private object ResidencyOutput : HandsFreeOutput {
    override fun state(state: HandsFreeState, message: String?, extras: Map<String, Any?>) {}
    override fun voiceEvent(name: String, data: Map<String, Any?>) {}
}

private val residencyTurns = TurnStarter { _, _, _, _, _ -> TurnHandle {} }
private val residencySpeaker = object : Speaker {
    override fun speak(text: String, language: String?, done: (problem: String?) -> Unit): Boolean = false
    override fun stop() {}
}

/** Each hands-free session holds its own pin from start until stop or failure; a repeated start holds nothing more. */
private fun handsFreeSessionsPin(identity: Identity) = withRig { rig ->
    loadedAfterOneTranscription(rig, identity)
    val first = HandsFreeSession(ResidencyCapture(), residencyTurns, residencySpeaker, ResidencyOutput, speechPin = { rig.holder.pin() })
    val second = HandsFreeSession(ResidencyCapture(), residencyTurns, residencySpeaker, ResidencyOutput, speechPin = { rig.holder.pin() })
    first.start("en", "{}")
    check(rig.residency().pins == 1) { "a started session pins: ${rig.residency().pins}" }
    first.start("en", "{}")
    check(rig.residency().pins == 1) { "a repeated start is ignored and holds no extra pin" }
    second.start("en", "{}")
    check(rig.residency().pins == 2) { "two sessions, two pins" }
    first.stop(); first.stop()
    check(rig.residency().pins == 1) { "stopping one session releases its pin once" }
    rig.tasks.advance(SPEECH_IDLE_UNLOAD_MILLIS * 2)
    check(rig.engine.closes == 0) { "the remaining session keeps the engine loaded" }
    val failing = HandsFreeSession(ResidencyCapture(failStart = "The microphone is unavailable."), residencyTurns, residencySpeaker, ResidencyOutput, speechPin = { rig.holder.pin() })
    failing.start("en", "{}")
    check(rig.residency().pins == 1 && failing.current == HandsFreeState.ERROR) { "a session that cannot open the microphone holds no pin" }
    second.stop()
    check(rig.residency().pins == 0) { "no pins left" }
    rig.tasks.advance(SPEECH_IDLE_UNLOAD_MILLIS)
    check(rig.engine.closes == 1 && rig.residency().state == SpeechModelState.ON_DEMAND) { "unloaded after the sessions stopped" }
}

/** No selected model: the state is none, and nothing is pinned or armed. */
private fun noModelSelectedIsNone() = withRig(hasModel = false) { rig ->
    check(rig.residency().state == SpeechModelState.NONE && !rig.residency().loaded && rig.residency().pins == 0) { "no model: ${rig.residency()}" }
    check(rig.residency().idleUnloadMillis == SPEECH_IDLE_UNLOAD_MILLIS)
}

/** Removing the selected model: a pin or a queued transcription refuses; otherwise the engine is closed before the file goes. */
private fun removalReleasesTheEngine(identity: Identity) = withRig { rig ->
    check(rig.holder.releaseForRemoval() == null) { "nothing loaded: nothing to release" }
    loadedAfterOneTranscription(rig, identity)
    val pin = rig.holder.pin()
    check(rig.holder.releaseForRemoval() == SpeechEngineHolder.REMOVAL_PINNED && rig.engine.closes == 0 && rig.residency().loaded) { "a hands-free pin refuses and keeps the engine" }
    pin.close()
    rig.gate = CountDownLatch(1)
    val job = rig.transcribe(identity)
    while (rig.started.get() < 2) Thread.sleep(2)
    check(rig.holder.releaseForRemoval() == SpeechEngineHolder.REMOVAL_BUSY && rig.engine.closes == 0) { "a running transcription refuses" }
    rig.gate!!.countDown(); rig.finish(job)
    check(rig.holder.releaseForRemoval() == null && rig.engine.closes == 1 && !rig.residency().loaded) { "idle: the engine is closed before the file is deleted" }
    check(rig.residency().state == SpeechModelState.ON_DEMAND) { "released and unpinned is on demand: ${rig.residency()}" }
}
