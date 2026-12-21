package nodellm.gateway

import nodellm.core.*
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * DictationSession on the host, without wall-clock waits: the outcome wait of a queued job is scheduled by the check, and the
 * check runs it on its own thread after the job has finished (fake jobs) or with the real queue, where the wait returns when
 * the job's engine call ends. Fake capture, device, output and transcriber cover the state machine; the last section runs the
 * real QueuedDictationTranscriber over the real speech queue and a fake engine.
 */
private class DictCapture : AudioCapture {
    var sink: CaptureSink? = null
    var starts = 0
    var stops = 0
    var failStart: String? = null
    var routeFailures = 0
    override fun routeFailed() { routeFailures++ }
    override fun start(sink: CaptureSink) { starts++; failStart?.let { throw CaptureUnavailable(it) }; this.sink = sink }
    override fun stop() { stops++ }
    fun feed(samples: ShortArray, chunk: Int = 1600) { var at = 0; while (at < samples.size) { sink!!.audio(samples.copyOfRange(at, minOf(samples.size, at + chunk))); at += chunk } }
}

private class DictDevice : DictationDevice {
    var isVisible = true
    var isPermitted = true
    var handsFree = false
    override fun visible() = isVisible
    override fun permitted() = isPermitted
    override fun handsFreeRunning() = handsFree
}

/** A fake queued job: the outcome is set by the check, and [await] never waits for a job that has not finished. */
private class DictFakeJob : DictationJob {
    private val done = CountDownLatch(1)
    @Volatile var outcome: SpeechOutcome? = null
    @Volatile var cancelled = false
    fun finish(result: SpeechOutcome) { outcome = result; done.countDown() }
    override fun await(timeoutMillis: Long): SpeechOutcome? {
        check(done.count == 0L) { "the outcome was awaited before the fake job finished" }
        return outcome
    }
    override fun cancel() { cancelled = true }
}

private class DictTranscriber : DictationTranscriber {
    var reason: String? = null
    var throwOnSubmit: String? = null
    val languages = CopyOnWriteArrayList<String?>()
    val audio = CopyOnWriteArrayList<DecodedAudio>()
    val jobs = CopyOnWriteArrayList<DictFakeJob>()
    override fun unavailable() = reason
    override fun submit(audio: DecodedAudio, language: String?, session: String?): DictationJob {
        throwOnSubmit?.let { throw IllegalStateException(it) }
        this.audio += audio; languages += language
        return DictFakeJob().also { jobs += it }
    }
}

private class DictOutput : DictationOutput {
    val levels = CopyOnWriteArrayList<Double>()
    val transcripts = CopyOnWriteArrayList<String>()
    val errors = CopyOnWriteArrayList<Pair<DictationCode, String>>()
    override fun level(dbfs: Double) { levels += dbfs }
    override fun transcript(text: String) { transcripts += text }
    override fun error(code: DictationCode, message: String) { errors += code to message }
    val lastCode: DictationCode? get() = errors.lastOrNull()?.first
}

/** One fixture: the session's outcome waits are queued here and run by [settle] on the check's thread. */
private class DictRig(transcriber: DictationTranscriber? = null) {
    val capture = DictCapture(); val fake = DictTranscriber(); val device = DictDevice(); val out = DictOutput()
    private val settlements = ArrayList<() -> Unit>()
    var nanos = 0L
    var pins = 0
    val session = DictationSession(capture, transcriber ?: fake, device, out, speechPin = { pins++; AutoCloseable { pins-- } }, clock = { nanos },
        awaitOutcome = { settlements += it })
    /** Runs the pending outcome waits on this thread: each returns at once for a finished fake job, or when a real job ends. */
    fun settle() { while (settlements.isNotEmpty()) settlements.removeAt(0)() }
    fun quiet(seconds: Double = 1.0) = capture.feed(SyntheticPcm.noise(SyntheticPcm.seconds(seconds), 30))
    /** One spoken phrase followed by a quiet tail, as the segmenter confirms speech and ends it. */
    fun speak() = capture.feed(SyntheticPcm.speech(SyntheticPcm.seconds(1.0), 6000) + SyntheticPcm.noise(SyntheticPcm.seconds(1.2), 30, 5))
    fun recordSpeech(language: String? = "it") { session.start(language); quiet(); speak(); quiet(0.2) }
}

fun main() {
    // Capability: available with an active model; a reason code when the transcriber cannot serve.
    run {
        val rig = DictRig()
        check(rig.session.capability() == DictationCapability(true, null, maxMs = DictationSession.MAXIMUM_SECONDS * 1000L))
        rig.fake.reason = "No speech model is active. Install one in Models."
        check(rig.session.capability() == DictationCapability(false, DictationCode.NO_MODEL, maxMs = 60_000L, detail = "No speech model is active. Install one in Models.", code = "NO_MODEL")) { "unavailable reason is a code with the node text" }
    }

    // Refusals, in order, before any capture starts or job is queued.
    run {
        val rig = DictRig()
        rig.device.handsFree = true
        rig.session.start("it")
        check(rig.out.lastCode == DictationCode.MIC_BUSY && rig.capture.starts == 0) { "hands-free listening is MIC_BUSY" }
        rig.device.handsFree = false; rig.device.isVisible = false
        rig.session.start("it")
        check(rig.out.lastCode == DictationCode.NOT_VISIBLE && rig.capture.starts == 0) { "a hidden app is NOT_VISIBLE" }
        rig.device.isVisible = true; rig.device.isPermitted = false
        rig.session.start("it")
        check(rig.out.lastCode == DictationCode.PERMISSION_DENIED && rig.capture.starts == 0) { "no permission is PERMISSION_DENIED" }
        rig.fake.reason = SpeechEngineHolder.STARTING
        check(rig.session.capability() == DictationCapability(false, DictationCode.STARTING, maxMs = 60_000L, detail = SpeechEngineHolder.STARTING, code = "STARTING")) { "the cold start is its own state" }
        rig.device.isPermitted = true; rig.fake.reason = QueuedDictationTranscriber.NO_SPEECH_MODEL
        rig.session.start("it")
        check(rig.out.lastCode == DictationCode.NO_MODEL && rig.out.errors.last().second == QueuedDictationTranscriber.NO_SPEECH_MODEL) { "no model is NO_MODEL with the reason" }
        check(rig.capture.starts == 0 && rig.pins == 0 && rig.fake.jobs.isEmpty()) { "refused starts hold nothing" }
    }

    // Capture refusals: cannot open is MIC_FAILED with the capture's own text; a revoked permission or a hidden app during recording is named from the device state.
    run {
        val rig = DictRig()
        rig.capture.failStart = "The microphone is silenced or in use by another app."
        rig.session.start("it")
        check(rig.out.lastCode == DictationCode.MIC_FAILED && rig.out.errors.last().second == "The microphone is silenced or in use by another app." && rig.pins == 0) { "a microphone that cannot open is MIC_FAILED with the phone's text and the pin is released" }
        rig.capture.failStart = null
        rig.session.start("it"); rig.capture.sink!!.failed("The microphone opened but delivered no audio.")
        check(rig.out.lastCode == DictationCode.MIC_FAILED && rig.out.errors.last().second == "The microphone opened but delivered no audio." && !rig.session.active) { "a read or no-audio failure is MIC_FAILED, not MIC_BUSY" }
        rig.capture.failStart = null
        rig.session.start("it"); rig.quiet(0.2)
        rig.device.isVisible = false
        rig.capture.sink!!.failed("gone")
        check(rig.out.lastCode == DictationCode.NOT_VISIBLE && rig.pins == 0 && !rig.session.active) { "capture stopped while hidden is NOT_VISIBLE" }
        rig.device.isVisible = true
        rig.session.start("it"); rig.device.isPermitted = false; rig.capture.sink!!.failed("revoked")
        check(rig.out.lastCode == DictationCode.PERMISSION_DENIED) { "a revoked permission is PERMISSION_DENIED" }
    }

    // One job per stop, language passed through, the transcript is only text and the microphone is released before judging.
    run {
        val rig = DictRig()
        rig.session.start("it")
        rig.quiet(); rig.speak()
        check(rig.out.levels.isNotEmpty() && rig.out.levels.all { it.isFinite() && it <= 0.0 }) { "levels are reported while recording" }
        rig.quiet(0.2)
        rig.session.stop()
        check(rig.capture.stops >= 1 && rig.fake.jobs.size == 1 && rig.fake.languages.single() == "it") { "one job with the request language" }
        check(rig.out.transcripts.isEmpty() && rig.session.active) { "nothing is sent before the job completes" }
        rig.session.stop()
        check(rig.fake.jobs.size == 1) { "a second stop submits nothing" }
        rig.fake.jobs.single().finish(SpeechOutcome.Done(Transcription("  Ciao dal telefono  ", "it", 1200, 90)))
        rig.settle()
        check(rig.out.transcripts.single() == "Ciao dal telefono" && rig.out.errors.isEmpty()) { "the text is trimmed and sent, nothing else" }
        check(!rig.session.active && rig.pins == 0) { "the session is idle again and the pin is released" }
        check(rig.fake.audio.single().durationMs in 3_300..3_500) { "the recording is submitted as one utterance" }
        rig.recordSpeech(null)
        rig.session.stop()
        check(rig.fake.languages.last() == null) { "no language when the request names none" }
    }

    // Empty or silent recordings: no speech means NO_SPEECH and no job; all-zero samples are MIC_MUTED.
    run {
        val rig = DictRig()
        rig.session.start("it"); rig.quiet(1.5); rig.session.stop()
        check(rig.out.lastCode == DictationCode.NO_SPEECH && rig.fake.jobs.isEmpty()) { "quiet room is NO_SPEECH without a job" }
        rig.session.start("it"); rig.capture.feed(ShortArray(1600)); rig.session.stop()
        check(rig.out.lastCode == DictationCode.MIC_MUTED && rig.fake.jobs.isEmpty()) { "short all-zero recording is MIC_MUTED" }
        check(rig.out.errors.last().second == HandsFreeSession.MICROPHONE_MUTED && rig.capture.routeFailures == 1) { "a muted recording forgets the route" }
        val failuresBefore = rig.capture.routeFailures
        rig.session.start("it"); rig.capture.feed(ShortArray(SyntheticPcm.seconds(2.0)))
        check(rig.session.active) { "silence before the route ever delivered signal is not counted yet" }
        rig.capture.feed(ShortArray(SyntheticPcm.seconds(4.0)))
        check(rig.out.lastCode == DictationCode.MIC_MUTED && rig.capture.stops >= 2 && !rig.session.active && rig.capture.routeFailures == failuresBefore + 1) { "a route that never delivers stops the recording after the longer bound and is forgotten" }
        rig.session.start("it"); rig.quiet(0.2); rig.capture.feed(ShortArray(SyntheticPcm.seconds(1.9)))
        check(rig.session.active) { "under two seconds of silence after signal keeps recording" }
        rig.capture.feed(ShortArray(SyntheticPcm.seconds(0.2)))
        check(rig.out.lastCode == DictationCode.MIC_MUTED && !rig.session.active) { "two seconds of digital silence after signal stop the recording" }
        val before = rig.out.errors.size
        rig.recordSpeech(); rig.session.stop()
        rig.fake.jobs.single().finish(SpeechOutcome.Done(Transcription("   ", "it", 100, 5)))
        rig.settle()
        check(rig.out.errors.size == before + 1 && rig.out.lastCode == DictationCode.NO_SPEECH && rig.out.transcripts.isEmpty()) { "a blank transcript is NO_SPEECH" }
    }

    // A cancelled job that this session did not cancel (stopped elsewhere) is an error, never a silent hang until the wait bound.
    run {
        val rig = DictRig()
        rig.recordSpeech(); rig.session.stop()
        rig.fake.jobs.single().finish(SpeechOutcome.Cancelled)
        rig.settle()
        check(rig.out.lastCode == DictationCode.TRANSCRIPTION_FAILED && rig.out.errors.last().second == DictationSession.CANCELLED && !rig.session.active && rig.pins == 0) { "an outside cancel is TRANSCRIPTION_FAILED" }
        rig.recordSpeech(); rig.session.stop()
        val errors = rig.out.errors.size
        rig.session.cancel()
        rig.fake.jobs.last().finish(SpeechOutcome.Cancelled)
        rig.settle()
        check(rig.out.errors.size == errors) { "this session's own cancel stays silent" }
    }

    // Cancel: the queued job is cancelled, its later result is dropped, and a cancel during recording stops the microphone.
    run {
        val rig = DictRig()
        rig.recordSpeech(); rig.session.stop()
        val job = rig.fake.jobs.single()
        rig.session.cancel()
        check(job.cancelled && !rig.session.active && rig.pins == 0) { "cancel drops the queued job" }
        job.finish(SpeechOutcome.Done(Transcription("late", "it", 100, 5)))
        rig.settle()
        check(rig.out.transcripts.isEmpty() && rig.out.errors.isEmpty()) { "a cancelled job never reaches the page" }
        rig.session.start("it"); rig.quiet(0.2)
        rig.session.cancel()
        check(rig.capture.stops >= 1 && rig.fake.jobs.size == 1) { "cancel while recording stops the microphone and submits nothing" }
        rig.session.stop()
        check(rig.fake.jobs.size == 1) { "stop after cancel is a no-op" }
    }

    // Exclusion inside dictation: a second start while recording or transcribing is MIC_BUSY and opens nothing.
    run {
        val rig = DictRig()
        rig.session.start("it")
        rig.session.start("it")
        check(rig.out.lastCode == DictationCode.MIC_BUSY && rig.capture.starts == 1) { "a second start while recording is refused" }
        rig.session.cancel()
        rig.recordSpeech(); rig.session.stop()
        val started = rig.capture.starts
        rig.session.start("it")
        check(rig.out.lastCode == DictationCode.MIC_BUSY && rig.capture.starts == started) { "a start while transcribing is refused" }
        rig.session.cancel()
    }

    // Speech model refusal at submit: the page gets the reason and the session is idle again.
    run {
        val rig = DictRig()
        rig.fake.throwOnSubmit = "The queue is full. Try again later."
        rig.recordSpeech(); rig.session.stop()
        check(rig.out.lastCode == DictationCode.QUEUE_REFUSED && rig.out.errors.last().second == "The queue is full. Try again later." && !rig.session.active) { "a refused submit is reported" }
    }

    // A failed engine job is STT_UNAVAILABLE with its message; a cancelled one says nothing.
    run {
        val rig = DictRig()
        rig.recordSpeech(); rig.session.stop()
        rig.fake.jobs.single().finish(SpeechOutcome.Failed("TRANSCRIPTION_FAILED", "Transcription failed. Check the speech model and free RAM."))
        rig.settle()
        check(rig.out.lastCode == DictationCode.TRANSCRIPTION_FAILED && rig.out.errors.last().second.startsWith("Transcription failed")) { "engine failure is reported" }
        val other = DictRig()
        other.recordSpeech(); other.session.stop()
        other.fake.jobs.single().finish(SpeechOutcome.Cancelled)
        other.settle()
        check(other.out.lastCode == DictationCode.TRANSCRIPTION_FAILED && other.out.errors.size == 1 && other.out.transcripts.isEmpty() && !other.session.active) { "a job cancelled elsewhere is reported" }
    }

    // Level throttle: 1000 chunks over one second of fake time give at most 11 reports (first at once, then 10 per second).
    run {
        val rig = DictRig()
        rig.session.start("it")
        repeat(1000) { rig.nanos += 1_000_000L; rig.capture.sink!!.audio(SyntheticPcm.noise(320, 300, it.toLong())) }
        check(rig.out.levels.size in 9..11) { "level reports: ${rig.out.levels.size}" }
        rig.session.cancel()
    }

    // The 60 second cap: the recording is submitted once at the cap, and audio after it is ignored.
    run {
        val rig = DictRig()
        rig.session.start("it")
        rig.quiet(); rig.speak()
        rig.capture.feed(SyntheticPcm.noise(SyntheticPcm.seconds(60.0), 30), chunk = 16_000)
        check(rig.fake.jobs.size == 1 && rig.capture.stops >= 1) { "one job at the cap" }
        check(rig.fake.audio.single().durationMs == 60_000L) { "the cap is exactly 60 seconds: ${rig.fake.audio.single().durationMs}" }
        rig.capture.feed(SyntheticPcm.noise(SyntheticPcm.seconds(5.0), 30), chunk = 16_000)
        check(rig.fake.jobs.size == 1) { "audio after the cap submits nothing" }
        rig.fake.jobs.single().finish(SpeechOutcome.Cancelled)
        rig.settle()
    }

    // Queued transcriber over the real speech queue and a fake engine. Each outcome wait runs on this thread (rig.settle), so
    // the check continues only when the job has ended; no timing is asserted.
    val master = Identity("master", "native-master", Role.MASTER, Scopes.user)
    val english = ActiveSpeechModelRef("ggml-base.en", "/models/ggml-base.en.bin", "Base English", multilingual = false)
    val multilingual = english.copy(id = "ggml-base", path = "/models/ggml-base.bin", displayName = "Base", multilingual = true)
    class Queued(val engine: FakeSpeech = FakeSpeech(), var model: ActiveSpeechModelRef? = multilingual, var preferred: String? = null) : AutoCloseable {
        val jobs = JobEngine(PriorityScheduler(QueuePolicy()), null)
        private val service = SpeechService(jobs, fakeHolder(engine))
        private val active = object : ActiveSpeechModel { override fun current(): ActiveSpeechModelRef? = model }
        val transcriber = QueuedDictationTranscriber({ service }, { active }, master, { preferred })
        override fun close() = jobs.close()
    }
    fun queuedRig(queued: Queued): Pair<DictRig, DictationSession> = DictRig(queued.transcriber).let { it to it.session }

    Queued().use { queued ->
        val (rig, session) = queuedRig(queued)
        session.start("it-IT"); rig.quiet(); rig.speak(); rig.quiet(0.2); session.stop()
        rig.settle()
        check(queued.engine.calls.size == 1 && queued.engine.languages.single() == "it") { "one engine job, the explicit tag reduced to the engine code" }
        check(rig.out.transcripts.single() == "hello world") { "the engine text is sent" }
        session.start(null); rig.quiet(); rig.speak(); rig.quiet(0.2); session.stop()
        rig.settle()
        check(rig.out.transcripts.size == 2 && queued.engine.languages.last() == null) { "no preference and no request: automatic" }
    }
    Queued(preferred = "de").use { queued ->
        val (rig, session) = queuedRig(queued)
        session.start(null); rig.quiet(); rig.speak(); rig.quiet(0.2); session.stop()
        rig.settle()
        check(queued.engine.languages.single() == "de") { "the master's preference applies when the request names none" }
        queued.model = english
        session.start("fr"); rig.quiet(); rig.speak(); rig.quiet(0.2); session.stop()
        rig.settle()
        check(queued.engine.languages.last() == null && queued.engine.calls.size == 2) { "an English-only model never receives a language" }
    }
    Queued().use { queued ->
        queued.model = null
        val (rig, session) = queuedRig(queued)
        check(queued.transcriber.unavailable() == QueuedDictationTranscriber.NO_SPEECH_MODEL)
        session.start("it")
        check(rig.out.lastCode == DictationCode.NO_MODEL && rig.capture.starts == 0 && queued.engine.calls.isEmpty()) { "no model: refused before recording" }
    }
    // Cancel after stop: whether the job is still queued or already running, its outcome is Cancelled and nothing reaches the page.
    Queued(engine = FakeSpeech { _, fake -> fake.hold() }).use { queued ->
        val (rig, session) = queuedRig(queued)
        session.start("it"); rig.quiet(); rig.speak(); rig.quiet(0.2); session.stop()
        session.cancel()
        rig.settle()
        check(rig.out.transcripts.isEmpty() && rig.out.errors.isEmpty() && !session.active) { "cancel ends the job silently" }
    }

    println("DictationSessionChecks OK")
}
