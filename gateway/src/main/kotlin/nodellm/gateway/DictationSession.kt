package nodellm.gateway

/** Capability of dictation on this node: [reason] is set only when [available] is false; [maxMs] is the recording cap the page must honour. */
data class DictationCapability(val available: Boolean, val reason: DictationCode?, val maxMs: Long, val detail: String? = null, val code: String? = null)

/** The phone state dictation depends on: the app is visible, RECORD_AUDIO is granted, and hands-free is not listening. */
interface DictationDevice {
    fun visible(): Boolean
    fun permitted(): Boolean
    fun handsFreeRunning(): Boolean
}

/** What the page receives: the microphone level, the one transcript, or the reason it failed. */
interface DictationOutput {
    fun level(dbfs: Double)
    fun transcript(text: String)
    fun error(code: DictationCode, message: String)
}

/**
 * Push-to-talk dictation for the master's page (docs/speech.md, "Dictation"). [start] opens the microphone and records until
 * [stop] (or [MAXIMUM_SECONDS]); [stop] submits exactly ONE transcription through [transcriber] and the page gets only its text,
 * never a send. [cancel] discards the audio and any queued job. Recording uses the same capture, VAD levels and digital-silence
 * rule as hands-free: no speech confirmed by the segmenter means NO_SPEECH and no job is queued; all-zero samples mean MIC_MUTED.
 * Refusals are checked in order: hands-free listening (MIC_BUSY), visible app (NOT_VISIBLE), permission (PERMISSION_DENIED), speech
 * model (STT_UNAVAILABLE). Every entry point may be called from any thread; capture is stopped outside the lock.
 */
class DictationSession(
    private val capture: AudioCapture,
    private val transcriber: DictationTranscriber,
    private val device: DictationDevice,
    private val output: DictationOutput,
    private val speechPin: () -> AutoCloseable = { AutoCloseable {} },
    /** Diagnostics sink (the app writes it to the system log); never carries audio or text. */
    private val log: (String) -> Unit = {},
    private val clock: () -> Long = System::nanoTime,
    /** Runs the wait for a queued job's outcome. The default is a daemon thread; checks run it on their own thread. */
    private val awaitOutcome: (() -> Unit) -> Unit = { task -> Thread(task, "nodellm-dictation").apply { isDaemon = true }.start() },
) {
    private enum class Phase { IDLE, RECORDING, FINISHING, TRANSCRIBING }

    private val lock = Any()
    private var phase = Phase.IDLE
    private var generation = 0
    private var language: String? = null
    private var session: String? = null
    private var pin: AutoCloseable? = null
    private var recorded = ArrayList<ShortArray>()
    private var recordedSamples = 0
    private var segmenter = UtteranceSegmenter()
    private var silence = DigitalSilenceWatch()
    private var heardSpeech = false
    private var anyNonZero = false
    private var job: DictationJob? = null
    private val levels = LevelReporter()

    /** True while the microphone is open or a transcription is queued or running. */
    val active: Boolean get() = synchronized(lock) { phase != Phase.IDLE }

    fun capability(): DictationCapability {
        val reason = transcriber.unavailable()
        log("capability available=${reason == null} reason=$reason")
        return DictationCapability(available = reason == null, reason = reason?.let(::unavailableCode), detail = reason,
            code = reason?.let { when (unavailableCode(it)) { DictationCode.NO_MODEL -> SpeechEngineHolder.CODE_NO_MODEL; DictationCode.STARTING -> SpeechEngineHolder.CODE_STARTING; else -> SpeechEngineHolder.CODE_ENGINE_UNAVAILABLE } },
            maxMs = MAXIMUM_SECONDS * 1000L)
    }

    /** Opens the microphone and records. Refused with an error event when a precondition fails; nothing is recorded then. */
    fun start(language: String?, session: String? = null) {
        val token: Int
        synchronized(lock) {
            if (phase != Phase.IDLE) { fail(DictationCode.MIC_BUSY, if (phase == Phase.RECORDING) ALREADY_RECORDING else STILL_TRANSCRIBING); return }
            refusal()?.let { (code, message) -> fail(code, message); return }
            this.language = language; this.session = session
            recorded = ArrayList(); recordedSamples = 0; heardSpeech = false; anyNonZero = false
            segmenter = UtteranceSegmenter(); silence = DigitalSilenceWatch(); levels.reset()
            pin = speechPin()
            phase = Phase.RECORDING
            token = ++generation
        }
        try {
            capture.start(object : CaptureSink {
                override fun ready(extras: Map<String, Any?>) = Unit
                override fun audio(samples: ShortArray) = onAudio(token, samples)
                override fun failed(message: String) = captureFailed(token, message)
            })
        } catch (error: CaptureUnavailable) { captureFailed(token, error.message) }
    }

    /** Ends the recording and submits its one transcription. Ignored when nothing is being recorded. */
    fun stop() {
        val finish = synchronized(lock) { beginFinish() }
        if (finish) finishRecording()
    }

    /** Discards the recording and any queued or running transcription; no event is sent. */
    fun cancel() {
        val running: DictationJob?
        val stopCapture: Boolean
        synchronized(lock) {
            if (phase == Phase.IDLE) return
            stopCapture = phase == Phase.RECORDING || phase == Phase.FINISHING
            running = job
            generation++
            releaseLocked()
            phase = Phase.IDLE
        }
        running?.cancel()
        if (stopCapture) capture.stop()
    }

    /** One place for every error the page sees, so each one is also logged with its reason. */
    private fun fail(code: DictationCode, message: String) { log("error ${code.wire}: $message"); output.error(code, message) }

    /** The capability code of a transcriber refusal text: no selected model, or the engine itself unavailable. */
    private fun unavailableCode(reason: String) =
        if (reason == SpeechEngineHolder.STARTING) DictationCode.STARTING
        else if (reason == QueuedDictationTranscriber.NO_SPEECH_MODEL || reason == SpeechEngineHolder.NO_MODEL) DictationCode.NO_MODEL else DictationCode.STT_UNAVAILABLE

    private fun refusal(): Pair<DictationCode, String>? = when {
        device.handsFreeRunning() -> DictationCode.MIC_BUSY to HANDS_FREE_RUNNING
        !device.visible() -> DictationCode.NOT_VISIBLE to NOT_VISIBLE
        !device.permitted() -> DictationCode.PERMISSION_DENIED to NO_PERMISSION
        else -> transcriber.unavailable()?.let { unavailableCode(it) to it }
    }

    private fun onAudio(token: Int, samples: ShortArray) {
        var stopCapture = false
        var finish = false
        var muted = false
        val now = clock()
        synchronized(lock) {
            if (token != generation || phase != Phase.RECORDING) return
            if (silence.feed(samples)) {
                abandonLocked(DictationCode.MIC_MUTED, HandsFreeSession.MICROPHONE_MUTED)
                stopCapture = true; muted = true
            } else {
                if (!anyNonZero && samples.any { it.toInt() != 0 }) anyNonZero = true
                levels.accept(samples, now)?.let { output.level(it) }
                val kept = if (samples.size > MAXIMUM_SAMPLES - recordedSamples) samples.copyOf(MAXIMUM_SAMPLES - recordedSamples) else samples
                recorded.add(kept); recordedSamples += kept.size
                if (segmenter.accept(samples).isNotEmpty()) heardSpeech = true // speech confirmed (a click is not)
                if (recordedSamples >= MAXIMUM_SAMPLES) finish = beginFinish()
            }
        }
        if (muted) capture.routeFailed()
        if (stopCapture) capture.stop() // safe from the capture thread, outside the lock
        if (finish) finishRecording()
    }

    /** The capture stopped by itself, or could not start: permission and visibility are read from the device state; any other failure reports the capture's own [message] as MIC_FAILED. */
    private fun captureFailed(token: Int, message: String?) {
        synchronized(lock) {
            if (token != generation || phase != Phase.RECORDING) return
            when {
                !device.permitted() -> abandonLocked(DictationCode.PERMISSION_DENIED, NO_PERMISSION)
                !device.visible() -> abandonLocked(DictationCode.NOT_VISIBLE, NOT_VISIBLE)
                else -> abandonLocked(DictationCode.MIC_FAILED, message?.takeIf { it.isNotBlank() } ?: MICROPHONE_FAILED)
            }
        }
    }

    /** Under the lock: moves a recording to FINISHING, so no more audio is accepted. Returns true when the caller must finish it. */
    private fun beginFinish(): Boolean {
        if (phase != Phase.RECORDING) return false
        generation++
        phase = Phase.FINISHING
        return true
    }

    /** Outside the lock: the microphone is released first, so no audio can arrive while the recording is judged. */
    private fun finishRecording() {
        capture.stop()
        synchronized(lock) { judgeAndSubmitLocked() }
    }

    private fun judgeAndSubmitLocked() {
        if (phase != Phase.FINISHING) return
        val total = recordedSamples
        val samples = ShortArray(total)
        var at = 0
        for (part in recorded) { part.copyInto(samples, at); at += part.size }
        recorded = ArrayList(); recordedSamples = 0
        releaseLocked()
        when {
            total > 0 && !anyNonZero -> { phase = Phase.IDLE; capture.routeFailed(); fail(DictationCode.MIC_MUTED, HandsFreeSession.MICROPHONE_MUTED) }
            !heardSpeech -> { phase = Phase.IDLE; fail(DictationCode.NO_SPEECH, NO_SPEECH) }
            else -> submitLocked(samples)
        }
    }

    private fun submitLocked(samples: ShortArray) {
        val submitted = try {
            transcriber.submit(DecodedAudio(Pcm.toFloat(samples), VadParameters.SAMPLE_RATE), language, session)
        } catch (error: RuntimeException) {
            phase = Phase.IDLE
            val text = error.message ?: STT_UNAVAILABLE
            fail(when (text) { QueuedDictationTranscriber.QUEUE_FULL -> DictationCode.QUEUE_REFUSED; QueuedDictationTranscriber.NO_SPEECH_MODEL -> DictationCode.NO_MODEL; else -> unavailableCode(text) }, text)
            return
        }
        job = submitted
        phase = Phase.TRANSCRIBING
        val token = generation
        awaitOutcome { settle(token, submitted.await(WAIT_MILLIS)) }
    }

    private fun settle(token: Int, outcome: SpeechOutcome?) {
        synchronized(lock) {
            if (token != generation || phase != Phase.TRANSCRIBING) return
            val queued = job
            phase = Phase.IDLE
            job = null
            when (outcome) {
                null -> { queued?.cancel(); fail(DictationCode.TIMEOUT, TIMED_OUT) }
                is SpeechOutcome.Done -> {
                    val text = outcome.transcription.text.trim()
                    if (text.isEmpty()) fail(DictationCode.NO_SPEECH, NO_SPEECH) else output.transcript(text)
                }
                is SpeechOutcome.Failed -> fail(DictationCode.TRANSCRIPTION_FAILED, outcome.message)
                // This session's own cancel never gets here (it changes the generation first), so a cancelled job was stopped elsewhere.
                SpeechOutcome.Cancelled -> fail(DictationCode.TRANSCRIPTION_FAILED, CANCELLED)
            }
        }
    }

    /** Under the lock. Ends a recording that failed before a transcription was queued. The microphone is stopped by the caller. */
    private fun abandonLocked(code: DictationCode, message: String) {
        generation++
        releaseLocked()
        recorded = ArrayList(); recordedSamples = 0
        phase = Phase.IDLE
        fail(code, message)
    }

    private fun releaseLocked() {
        pin?.close()
        pin = null
    }

    companion object {
        /** The recording cap: the same 60 seconds as one hands-free turn. */
        const val MAXIMUM_SECONDS = 60
        const val MAXIMUM_SAMPLES = MAXIMUM_SECONDS * VadParameters.SAMPLE_RATE
        /** A queued job waits behind a running chat generation; the page is told when the bound passes. */
        private const val WAIT_MILLIS = 180_000L
        const val HANDS_FREE_RUNNING = "Hands-free is listening. Stop it before you dictate."
        const val NOT_VISIBLE = "Open NodeLLM to dictate. Android does not allow microphone use from the background."
        const val NO_PERMISSION = "Microphone permission is needed for dictation. Allow it for NodeLLM in the phone's app settings."
        const val MICROPHONE_FAILED = "The microphone could not be used."
        const val ALREADY_RECORDING = "Dictation is already recording."
        const val STILL_TRANSCRIBING = "The previous dictation is still being transcribed."
        const val NO_SPEECH = "No speech was heard."
        const val STT_UNAVAILABLE = "Speech-to-text is unavailable."
        const val CANCELLED = "The transcription was cancelled."
        const val TIMED_OUT = "The node did not finish the transcription in time. Try again."
    }
}
