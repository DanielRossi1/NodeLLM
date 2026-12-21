package nodellm.gateway

/**
 * States of a hands-free session; [wire] is the name sent to the page. [WAITING] is shown while the page reports that the run
 * waits for the person on screen (see [HandsFreeSession.wait]); the underlying turn state is kept and shown again on resume.
 */
enum class HandsFreeState(val wire: String) { IDLE("idle"), LISTENING("listening"), TRANSCRIBING("transcribing"), ANSWERING("answering"), SPEAKING("speaking"), WAITING("waiting"), ERROR("error") }

/** Why the run waits for the person on screen; [wire] is the reason sent to the page. */
enum class HandsFreeWaitReason(val wire: String) { APPROVAL("approval"), QUESTION("question") }

/** The capture could not start or went away; the message is shown to the master as is. */
class CaptureUnavailable(message: String) : RuntimeException(message)

/** Receives what the capture adapter produces. Calls come from the capture thread. */
interface CaptureSink {
    /** The microphone is open and delivering; [extras] describes it (for instance echo cancellation availability). */
    fun ready(extras: Map<String, Any?>)
    /** PCM16 mono 16 kHz samples, in order. */
    fun audio(samples: ShortArray)
    /** The capture stopped by itself (not visible, permission revoked, read error); it has released its resources. */
    fun failed(message: String)
}

/** Microphone capture at 16 kHz mono PCM16. [stop] releases everything, is idempotent and is safe from the capture thread. */
interface AudioCapture {
    /** Opens the microphone and starts delivering to [sink]; throws [CaptureUnavailable] when it cannot. */
    fun start(sink: CaptureSink)
    fun stop()

    /**
     * The session ended because the route this capture chose delivered only digital silence: forget it, so the next capture probes
     * again instead of starting from a route that went dead. Default: nothing remembered, nothing to forget.
     */
    fun routeFailed() {}
}

/** Listener of one turn. Events arrive in order from the turn's own thread; [ended] is called once, after the last event. */
interface TurnListener {
    fun event(event: VoiceEvent)
    fun ended()
}

fun interface TurnHandle { fun cancel() }

/** Starts one voice turn: STT job, then LLM job, then `speak`. Must not block. */
fun interface TurnStarter { fun start(utterance: DecodedAudio, language: String?, request: String, session: String?, listener: TurnListener): TurnHandle }

/**
 * Speaks the answer with the platform voice. [speak] must not block: it returns false when speaking is refused outright, and
 * later calls [done] once, with null when it finished or with a reason when it could not speak (for instance no voice for the
 * language). [done] is not called after [stop].
 */
interface Speaker {
    fun speak(text: String, language: String?, done: (problem: String?) -> Unit): Boolean
    fun stop()

    /**
     * Opens a spoken answer that is read while the model still writes it: sentences are [SpeechStream.add]ed as they complete, [SpeechStream.finish] says there
     * are no more, and [done] is called once, when everything added was played (or with the reason it could not be). [done] is not called after [stop].
     * Null when this voice cannot stream (the caller then speaks the whole text with [speak] once it is complete) or refuses.
     */
    fun stream(language: String?, done: (problem: String?) -> Unit): SpeechStream? = null

    /** Why this speaker cannot speak at all (no voice engine on the phone), or null when it can or it is still starting. */
    val unavailableReason: String? get() = null

    companion object {
        /** What the owner reads when nothing can speak: the app's own voice model is the way to fix it. */
        const val NO_VOICE = "No voice model is active. Install one in Models."
    }
}

/** One spoken answer being fed sentence by sentence (see [Speaker.stream]). Calls come from the session; sentences are final, in reading order. */
interface SpeechStream {
    /** Queues one cleaned sentence behind the ones before it; synthesis of the next runs while the previous plays. */
    fun add(sentence: String)
    /** No more sentences: the stream ends (and reports done) after the last one played. */
    fun finish()
}

/** What the page sees: state changes and every voice-turn event with the SSE name and data. */
interface HandsFreeOutput {
    fun state(state: HandsFreeState, message: String?, extras: Map<String, Any?>)
    fun voiceEvent(name: String, data: Map<String, Any?>)
    /** The microphone level in dBFS, at most [LevelReporter.MAXIMUM_REPORTS_PER_SECOND] times a second while listening. Optional. */
    fun level(dbfs: Double) {}
}

/**
 * Fails when [samples] stay exactly zero for the limit: the phone delivers digital silence when the microphone is off in privacy
 * settings. The limit is [limitSamples] once the route has delivered signal in this session (a route that proved itself and then goes
 * silent is muted or lost), and the longer [BEFORE_SIGNAL_SAMPLES] until it has: the route selector already probed the route, so
 * leading zeros are a slow start, not a verdict. Any non-zero sample resets the count.
 */
class DigitalSilenceWatch(private val limitSamples: Long = LIMIT_SAMPLES) {
    private var zeros = 0L
    private var heardSignal = false
    fun feed(samples: ShortArray): Boolean {
        for (sample in samples) { if (sample.toInt() != 0) { heardSignal = true; zeros = 0; return false } }
        zeros += samples.size
        return zeros >= if (heardSignal) limitSamples else maxOf(limitSamples, BEFORE_SIGNAL_SAMPLES)
    }
    companion object {
        /** Dictation: a short, attended recording. */
        const val LIMIT_SAMPLES = 2L * VadParameters.SAMPLE_RATE
        /** Hands-free listens for a long time while idle, and a noise-gated microphone delivers exact zeros between words: only a long stretch of them means muted. */
        const val HANDS_FREE_LIMIT_SAMPLES = 20L * VadParameters.SAMPLE_RATE
        const val BEFORE_SIGNAL_SAMPLES = 6L * VadParameters.SAMPLE_RATE
    }
}

/**
 * The hands-free loop, platform-agnostic and deterministic (docs/speech.md, "Hands-free"). Capture, VAD and segmentation run
 * here; everything node-side goes through [turns], the gateway voice turn (STT job, then LLM job after STT, then speak). One turn
 * at a time. A complete utterance of at least [REPLACE_VOICED_MILLIS] of voice
 * heard while a turn is transcribing or answering replaces that turn (its `cancelled` event names the stage); shorter ones (and any
 * below [MINIMUM_VOICED_MILLIS]) are dropped before the STT and the turn goes on. The session is half-duplex: while the voice speaks, and
 * [ECHO_TAIL_SAMPLES] after it really stopped, the capture does not feed the segmenter, because without echo cancellation the phone hears
 * itself. Only when the capture reports `echoCancellation` in [CaptureSink.ready] does speech while speaking stop the voice (barge-in).
 * [speechPin] is taken when listening starts and released when the session stops or fails: while it is held the speech engine
 * stays loaded (docs/speech.md, "Residency").
 * While the page reports a wait ([wait]), capture and VAD keep running but utterances are dropped (no turn), speech neither cancels
 * a running turn nor stops the voice, and the state is [HandsFreeState.WAITING]; [resume] or [stop] ends the wait.
 * Every entry point may be called from any thread; ports are called under one lock and must not block or call back synchronously.
 */
class HandsFreeSession(private val capture: AudioCapture, private val turns: TurnStarter, private val speaker: Speaker, private val output: HandsFreeOutput,
                       private val speechPin: () -> AutoCloseable = { AutoCloseable {} }, private val clock: () -> Long = System::nanoTime,
                       private val log: (String) -> Unit = {}) {
    private val lock = Any()
    private var pin: AutoCloseable? = null
    private var state = HandsFreeState.IDLE
    private var waitReason: HandsFreeWaitReason? = null // non-null while the run waits for the person on screen
    private var generation = 0
    private var language: String? = null
    /** One id per listening run: the language detected on its first long utterance stays for the run ([SessionLanguagePin]). */
    private var sessionId: String? = null
    private var request = "{}"
    private var segmenter = UtteranceSegmenter()
    private var silence = DigitalSilenceWatch(DigitalSilenceWatch.HANDS_FREE_LIMIT_SAMPLES)
    private val levels = LevelReporter()
    private val trace = ListeningTrace(log)
    private var held = ArrayList<ShortArray>()
    private var heldSamples = 0
    private var turnSeq = 0
    private var handle: TurnHandle? = null
    private var turnLive = false
    private var speakSeq = 0
    /** The answer being read while the model writes it; null when none, or when the voice cannot stream (then [streamRefused] and the whole answer is spoken at the end). */
    private var stream: SpeechStream? = null
    private var streamRefused = false
    /**
     * Per turn: a stream was opened for this answer. Once it is (and after it ended or failed, [stream] is null again) the turn never opens another one and its final
     * `speak` event never reads the whole answer again: the sentences that were announced are the answer, so a failed voice cannot make the earlier part repeat or the later part lost.
     */
    private var turnStreamed = false
    private var heldVoicedMillis = 0
    /** Barge-in (speech stops the voice) is allowed only when the capture reported a working echo canceller; otherwise the session is half-duplex. */
    private var bargeIn = false
    /** Samples still to ignore after the voice ended: the room and the speaker's tail ring for a moment ([ECHO_TAIL_SAMPLES]). */
    private var deafSamples = 0

    /** The state the page sees: [HandsFreeState.WAITING] while a wait is reported, otherwise the turn state. */
    val current: HandsFreeState get() = synchronized(lock) { visible() }

    /** Starts listening. Ignored (state re-announced) when a session is already running. */
    fun start(language: String?, request: String) {
        val token: Int
        synchronized(lock) {
            if (state != HandsFreeState.IDLE && state != HandsFreeState.ERROR) { announce(null, emptyMap()); return }
            this.language = language; this.request = request; sessionId = java.util.UUID.randomUUID().toString()
            segmenter = UtteranceSegmenter(); silence = DigitalSilenceWatch(DigitalSilenceWatch.HANDS_FREE_LIMIT_SAMPLES); held = ArrayList(); heldSamples = 0; heldVoicedMillis = 0
            bargeIn = false; deafSamples = 0
            levels.reset(); trace.reset()
            token = ++generation
            pin = speechPin()
            state = HandsFreeState.LISTENING // announced by ready(), once the microphone is open
            log("start language=${language ?: "auto"}")
        }
        try {
            capture.start(object : CaptureSink {
                override fun ready(extras: Map<String, Any?>) {
                    val reason = speaker.unavailableReason // read once, outside the lock: a speaker may take its own locks
                    synchronized(lock) {
                        if (token == generation && state == HandsFreeState.LISTENING) {
                            bargeIn = extras["echoCancellation"] == true
                            log("echo cancel: ${if (bargeIn) "attached" else "unavailable"} -> barge-in ${if (bargeIn) "on" else "off"}")
                            log("microphone ready ${extras["captureSource"] ?: "?"}@${extras["captureRate"] ?: "?"}"); announce(reason, extras + ("voiceAvailable" to (reason == null))) }
                    }
                }
                override fun audio(samples: ShortArray) = onAudio(token, samples)
                override fun failed(message: String) = fail(token, message)
            })
        } catch (error: CaptureUnavailable) { fail(token, error.message ?: "The microphone is unavailable.") }
    }

    /** Replaces the request options used by the next turns (the running turn keeps its own). */
    fun updateRequest(request: String) { synchronized(lock) { this.request = request } }

    /**
     * The run waits for the person on screen. Ignored when no session runs. Utterances are dropped and speech does not
     * cancel or stop anything until [resume]; a second call only changes the reason.
     */
    fun wait(reason: HandsFreeWaitReason) {
        synchronized(lock) {
            if (state == HandsFreeState.IDLE || state == HandsFreeState.ERROR) return
            waitReason = reason
            // Speech begun during the wait, and its tail after resume, never becomes a turn. The noise floor is kept.
            held.clear(); heldSamples = 0; heldVoicedMillis = 0; segmenter.discardPending()
            announce(null, mapOf("reason" to reason.wire))
        }
    }

    /** The run no longer waits for the person: the turn state is shown again. Ignored when no wait is reported. */
    fun resume() {
        synchronized(lock) {
            if (waitReason == null) return
            waitReason = null
            segmenter.discardPending() // speech still in progress from the wait is dropped with its tail; the floor is kept
            announce(null, emptyMap())
        }
    }

    /** Stops listening, speaking and any turn; releases the microphone. */
    fun stop(message: String? = null) {
        synchronized(lock) {
            if (state == HandsFreeState.IDLE) return
            log("stop from ${state.wire}")
            generation++; teardown(); enter(HandsFreeState.IDLE, message, emptyMap())
        }
        capture.stop()
    }

    private fun fail(token: Int, message: String) {
        synchronized(lock) {
            if (token != generation || state == HandsFreeState.IDLE) return
            log("failed: $message")
            generation++; teardown(); enter(HandsFreeState.ERROR, message, emptyMap())
        }
        capture.stop()
    }

    /** Cancels the turn and the voice and forgets partial audio; the state is set by the caller. */
    private fun teardown() {
        cancelTurn(); stopSpeaking()
        held.clear(); heldSamples = 0; heldVoicedMillis = 0; segmenter.discardPending()
        waitReason = null
        pin?.close(); pin = null
    }

    private fun visible(): HandsFreeState = if (waitReason != null) HandsFreeState.WAITING else state

    private fun announce(message: String?, extras: Map<String, Any?>) = output.state(visible(), message, extras)

    private fun enter(next: HandsFreeState, message: String?, extras: Map<String, Any?> = emptyMap()) {
        state = next
        announce(message, extras)
    }

    private fun cancelTurn() {
        val running = handle
        turnSeq++; handle = null; turnLive = false; streamRefused = false; turnStreamed = false
        running?.cancel()
    }

    private fun stopSpeaking() { speakSeq++; stream = null; if (state == HandsFreeState.SPEAKING) speaker.stop() }

    private fun onAudio(token: Int, samples: ShortArray) {
        val muted: Boolean
        val now = clock()
        synchronized(lock) {
            if (token != generation || state == HandsFreeState.IDLE || state == HandsFreeState.ERROR) return
            muted = silence.feed(samples)
            if (muted) { log("microphone returned only digital silence"); generation++; teardown(); enter(HandsFreeState.ERROR, MICROPHONE_MUTED) }
            else {
                levels.accept(samples, now)?.let { output.level(it) }
                if (deaf(samples.size)) segmenter.discardPending() // half-duplex: the app's own voice is never an utterance
                else for (event in segmenter.accept(samples)) when (event) {
                    is SegmenterEvent.SpeechStart -> log("speech start in ${visible().wire}")
                    is SegmenterEvent.SpeechConfirmed -> { log("speech confirmed in ${visible().wire}"); speechConfirmed() }
                    is SegmenterEvent.Utterance -> utterance(event)
                }
                trace.accept(samples, now, visible().wire, segmenter.noiseFloorDb, segmenter.speaking)
            }
        }
        if (muted) { capture.routeFailed(); capture.stop() } // safe from the capture thread, outside the lock
    }

    /** True while the microphone must not feed the segmenter: the voice speaks without echo cancellation, or just stopped. */
    private fun deaf(samples: Int): Boolean {
        if (state == HandsFreeState.SPEAKING && !bargeIn) return true
        if (deafSamples <= 0) return false
        deafSamples -= samples
        return true
    }

    /**
     * Speech of at least [MINIMUM_VOICED_MILLIS] voiced: the voice stops only now, never on a bare speech start, because a blip, a cough or the
     * room's echo that ends as a dropped utterance must not cut the answer. It never cancels a turn by itself: only a complete, substantial
     * utterance replaces one ([utterance]).
     */
    private fun speechConfirmed() {
        if (waitReason != null) return // the person answers on screen: speech neither cancels nor stops anything
        if (state == HandsFreeState.SPEAKING) {
            // Only reached with barge-in on. The model may still be writing the answer that is being read: stopping the voice stops that run too.
            stopSpeaking(); if (turnLive) cancelTurn()
            enter(HandsFreeState.LISTENING, null)
        }
    }

    private fun utterance(event: SegmenterEvent.Utterance) {
        if (waitReason != null) { log("utterance dropped while waiting for the screen"); held.clear(); heldSamples = 0; heldVoicedMillis = 0; return } // echo or speech during a wait: never a turn
        held.add(event.samples); heldSamples += event.samples.size; heldVoicedMillis += event.voicedMillis
        if (event.split && heldSamples < MAXIMUM_HELD_SAMPLES) return
        val voiced = heldVoicedMillis
        val inFlight = turnLive && (state == HandsFreeState.TRANSCRIBING || state == HandsFreeState.ANSWERING)
        val needed = if (inFlight) REPLACE_VOICED_MILLIS else MINIMUM_VOICED_MILLIS
        if (voiced < needed) {
            log("utterance dropped: ${voiced} ms voiced < $needed ms${if (inFlight) " (turn in flight kept)" else ""}")
            held.clear(); heldSamples = 0; heldVoicedMillis = 0
            return
        }
        if (inFlight) { log("utterance ${voiced} ms voiced replaces the turn in flight"); cancelTurn() }
        val audio = FloatArray(heldSamples)
        var at = 0
        for (part in held) { for (sample in part) audio[at++] = sample / 32768f }
        held.clear(); heldSamples = 0; heldVoicedMillis = 0
        log("utterance ${audio.size * 1000L / VadParameters.SAMPLE_RATE} ms: turn starts")
        startTurn(DecodedAudio(audio, VadParameters.SAMPLE_RATE))
    }

    private fun startTurn(audio: DecodedAudio) {
        cancelTurn()
        val seq = ++turnSeq
        turnLive = true
        enter(HandsFreeState.TRANSCRIBING, null)
        handle = turns.start(audio, language, request, sessionId, object : TurnListener {
            override fun event(event: VoiceEvent) = turnEvent(seq, event)
            override fun ended() = turnEnded(seq)
        })
    }

    private fun turnEvent(seq: Int, event: VoiceEvent) {
        synchronized(lock) {
            output.voiceEvent(event.name, event.data)
            log("turn event ${event.name}${if (event.name == "failed") " stage=${event.data["stage"]} code=${event.data["code"]} message=${event.data["message"]}" else ""}${if (seq != turnSeq || !turnLive) " (stale)" else ""}")
            if (seq != turnSeq || !turnLive) return
            when (event.name) {
                "answering" -> if (state == HandsFreeState.TRANSCRIBING) enter(HandsFreeState.ANSWERING, null)
                "sentence" -> sentence(event.data["text"]?.toString().orEmpty(), event.data["language"]?.toString()?.takeIf { it.isNotBlank() } ?: language)
                "speak" -> finishAnswer(event.data["text"]?.toString().orEmpty(), event.data["language"]?.toString()?.takeIf { it.isNotBlank() } ?: language)
                // A fragment with no recognisable speech is normal in a loop that listens all the time: logged above, not shown.
                "failed" -> { turnLive = false; stopSpeaking(); enter(HandsFreeState.LISTENING, if (event.data["code"] == NO_SPEECH_CODE) null else event.data["message"]?.toString()) }
                "cancelled" -> { turnLive = false; stopSpeaking(); enter(HandsFreeState.LISTENING, null) }
                "done" -> { turnLive = false; if (state != HandsFreeState.SPEAKING) enter(HandsFreeState.LISTENING, null) }
            }
        }
    }

    private fun turnEnded(seq: Int) {
        synchronized(lock) {
            if (seq != turnSeq || !turnLive) return
            // The stream ended without a terminal event: do not stay stuck in a turn state.
            log("turn ended without a terminal event")
            turnLive = false
            if (state == HandsFreeState.TRANSCRIBING || state == HandsFreeState.ANSWERING) enter(HandsFreeState.LISTENING, null)
        }
    }

    /**
     * A completed sentence of the answer that is still being written: it is read at once (docs/speech.md, "Speaking while the model writes"). The first one
     * opens the voice and the state becomes `speaking` while the turn goes on; a voice that cannot stream is left alone and reads the whole answer at the end.
     */
    private fun sentence(text: String, lang: String?) {
        if (streamRefused || text.isBlank()) return
        if (stream == null) {
            if (turnStreamed) return // its stream ended or failed: this turn does not open a second one (the earlier sentences would be lost or repeated)
            val token = ++speakSeq
            val opened = speaker.stream(lang) { problem -> spoken(token, problem) }
            if (opened == null) { streamRefused = true; return }
            segmenter.discardPending(); held.clear(); heldSamples = 0; heldVoicedMillis = 0 // speech heard before the voice starts is not carried over it
            stream = opened; turnStreamed = true
            enter(HandsFreeState.SPEAKING, null)
            log("speak streaming language=${lang ?: "auto"}")
        }
        stream?.add(text)
    }

    /**
     * The turn's `speak` event. An open stream is told there are no more sentences. A turn whose sentences were spoken by a stream that already ended or failed has nothing
     * left to read (never the whole answer again). Only an answer that was never streamed (no sentence announced, or a voice that cannot stream) is read whole here.
     */
    private fun finishAnswer(text: String, lang: String?) {
        val open = stream
        if (open != null) open.finish()
        else if (turnStreamed) log("speak: the streamed answer already ended, nothing to read")
        else speak(text, lang)
    }

    private fun speak(text: String, lang: String?) {
        val token = ++speakSeq
        segmenter.discardPending(); held.clear(); heldSamples = 0; heldVoicedMillis = 0 // speech heard before the voice starts is not carried over it
        enter(HandsFreeState.SPEAKING, null)
        log("speak ${text.length} chars language=${lang ?: "auto"}")
        val accepted = speaker.speak(text, lang) { problem -> spoken(token, problem) }
        if (!accepted) enter(HandsFreeState.LISTENING, speaker.unavailableReason ?: Speaker.NO_VOICE)
    }

    private fun spoken(token: Int, problem: String?) {
        synchronized(lock) { if (token == speakSeq && state == HandsFreeState.SPEAKING) { stream = null; log("spoken${problem?.let { ": $it" } ?: ""}"); deafSamples = ECHO_TAIL_SAMPLES; enter(HandsFreeState.LISTENING, problem) } }
    }

    companion object {
        const val MICROPHONE_MUTED = "The microphone returned only digital silence. It may be turned off in the phone's privacy settings (Quick settings > Microphone access)."
        /** Held split parts of one long speech are joined into one turn up to this length (60 s). */
        const val MAXIMUM_HELD_SAMPLES = 60 * VadParameters.SAMPLE_RATE
        /** Voiced time below which an utterance is a blip and never reaches the STT. */
        const val MINIMUM_VOICED_MILLIS = 400
        /** Voiced time an utterance needs to replace a turn already transcribing or answering. */
        const val REPLACE_VOICED_MILLIS = 600
        /** Capture ignored after the voice really stopped playing (300 ms). */
        const val ECHO_TAIL_SAMPLES = 3 * VadParameters.SAMPLE_RATE / 10
        const val NO_SPEECH_CODE = "NO_SPEECH"
    }
}

/**
 * Diagnostics of one hands-free run, at most one line per [intervalNanos]: what the microphone delivered (samples, peak, RMS in dBFS),
 * what the segmenter makes of it (noise floor, the level a frame must reach to count as voice) and the session state. It exists so a
 * run that hears nothing says why: a route whose level stays below the voiced threshold shows peak and RMS under it, a stalled reader
 * shows no lines at all. Time is passed in by the caller; not thread-safe (called under the session lock).
 */
class ListeningTrace(private val log: (String) -> Unit, private val intervalNanos: Long = INTERVAL_NANOS) {
    private var samples = 0L
    private var peak = 0
    private var sumSquares = 0.0
    private var lastNanos = 0L
    private var started = false

    fun reset() { samples = 0; peak = 0; sumSquares = 0.0; started = false }

    fun accept(chunk: ShortArray, nowNanos: Long, state: String, floorDb: Double, speaking: Boolean) {
        if (!started) { started = true; lastNanos = nowNanos }
        for (sample in chunk) { val value = kotlin.math.abs(sample.toInt()); if (value > peak) peak = value }
        sumSquares += AudioLevel.sumSquares(chunk)
        samples += chunk.size
        if (nowNanos - lastNanos < intervalNanos) return
        val rms = AudioLevel.dbfs(sumSquares, samples.toInt().coerceAtLeast(1))
        log("listening state=$state samples=$samples peak=$peak rms=${"%.1f".format(java.util.Locale.ROOT, rms)}dB floor=${"%.1f".format(java.util.Locale.ROOT, floorDb)}dB " +
            "voiced>=${"%.1f".format(java.util.Locale.ROOT, VadParameters.voicedThresholdDb(floorDb))}dB speaking=$speaking")
        samples = 0; peak = 0; sumSquares = 0.0; lastNanos = nowNanos
    }

    companion object { const val INTERVAL_NANOS = 2_000_000_000L }
}
