package nodellm.gateway

import nodellm.core.*
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

private class FakeCapture : AudioCapture {
    var sink: CaptureSink? = null
    var stops = 0
    var routeFailures = 0
    var failStart: String? = null
    var echoCancellation = true
    override fun routeFailed() { routeFailures++ }
    override fun start(sink: CaptureSink) { failStart?.let { throw CaptureUnavailable(it) }; this.sink = sink; sink.ready(mapOf("echoCancellation" to echoCancellation, "noiseSuppression" to false)) }
    override fun stop() { stops++ }
    fun feed(samples: ShortArray, chunk: Int = 1600) { var at = 0; while (at < samples.size) { sink!!.audio(samples.copyOfRange(at, minOf(samples.size, at + chunk))); at += chunk } }
}

private class FakeTurn(val audio: DecodedAudio, val language: String?, val request: String, val listener: TurnListener) : TurnHandle {
    var cancelled = false
    override fun cancel() { cancelled = true }
    fun emit(name: String, vararg data: Pair<String, Any?>) = listener.event(VoiceEvent(name, mapOf(*data)))
}

private class FakeTurns : TurnStarter {
    val started = CopyOnWriteArrayList<FakeTurn>()
    override fun start(utterance: DecodedAudio, language: String?, request: String, session: String?, listener: TurnListener): TurnHandle = FakeTurn(utterance, language, request, listener).also { started += it }
}

private class FakeSpeaker : Speaker {
    var spoken = ArrayList<String>(); var stops = 0; var accept = true; var done: ((String?) -> Unit)? = null; var reason: String? = null
    /** Whether the voice can read while the model writes; [sentences] and [finished] record what a stream received. */
    var streams = false; val sentences = ArrayList<String>(); var finished = false; var streamOpens = 0
    override fun stream(language: String?, done: (String?) -> Unit): SpeechStream? {
        if (!streams) return null
        streamOpens++; this.done = done; finished = false
        return object : SpeechStream { override fun add(sentence: String) { sentences += sentence }; override fun finish() { finished = true } }
    }
    override val unavailableReason: String? get() = reason
    override fun speak(text: String, language: String?, done: (String?) -> Unit): Boolean { if (accept) { spoken += "$language:$text"; this.done = done }; return accept }
    override fun stop() { stops++; done = null }
}

private class Recorder : HandsFreeOutput {
    val states = CopyOnWriteArrayList<Pair<HandsFreeState, String?>>(); val extras = CopyOnWriteArrayList<Map<String, Any?>>(); val events = CopyOnWriteArrayList<String>()
    val levels = CopyOnWriteArrayList<Double>()
    override fun state(state: HandsFreeState, message: String?, extras: Map<String, Any?>) { states += state to message; this.extras += extras }
    override fun voiceEvent(name: String, data: Map<String, Any?>) { events += name }
    override fun level(dbfs: Double) { levels += dbfs }
    val last get() = states.last()
}

private class Rig {
    val capture = FakeCapture(); val turns = FakeTurns(); val speaker = FakeSpeaker(); val out = Recorder()
    var nanos = 0L // the fake clock of the level throttle
    val session = HandsFreeSession(capture, turns, speaker, out, clock = { nanos })
    val quiet = SyntheticPcm.noise(SyntheticPcm.seconds(1.0), 30)
    fun speak(seconds: Double = 1.0, amplitude: Int = 6000) = capture.feed(SyntheticPcm.speech(SyntheticPcm.seconds(seconds), amplitude) + SyntheticPcm.noise(SyntheticPcm.seconds(1.2), 30, 5))
    fun open(language: String? = "it") { session.start(language, """{"chat":"c1"}"""); capture.feed(quiet) }
}

fun main() {
    // The whole turn: listening, utterance, transcribing, answering, speaking, listening; every event is forwarded in order.
    run {
        val rig = Rig(); rig.open()
        check(rig.out.last.first == HandsFreeState.LISTENING && rig.out.extras.first()["echoCancellation"] == true) { "listening is announced with the capture features" }
        rig.speak()
        check(rig.turns.started.size == 1 && rig.session.current == HandsFreeState.TRANSCRIBING)
        val turn = rig.turns.started.single()
        check(turn.language == "it" && turn.request == """{"chat":"c1"}""" && turn.audio.sampleRate == 16000 && turn.audio.durationMs in 1000..2500) { "the utterance goes with language and options" }
        turn.emit("start"); turn.emit("transcribing", "stage" to "stt"); turn.emit("transcript", "text" to "hi")
        check(rig.session.current == HandsFreeState.TRANSCRIBING)
        turn.emit("answering", "stage" to "llm"); check(rig.session.current == HandsFreeState.ANSWERING)
        check(rig.speaker.spoken.isEmpty()) { "nothing is spoken before the answer is complete" }
        turn.emit("answer", "text" to "Ciao"); turn.emit("speak", "text" to "Ciao", "language" to "it")
        check(rig.session.current == HandsFreeState.SPEAKING && rig.speaker.spoken == listOf("it:Ciao"))
        turn.emit("done"); turn.listener.ended()
        check(rig.session.current == HandsFreeState.SPEAKING) { "done does not end speaking" }
        rig.speaker.done!!.invoke(null)
        check(rig.session.current == HandsFreeState.LISTENING)
        check(rig.out.events == listOf("start", "transcribing", "transcript", "answering", "answer", "speak", "done"))
        check(rig.out.states.map { it.first } == listOf(HandsFreeState.LISTENING, HandsFreeState.TRANSCRIBING, HandsFreeState.ANSWERING, HandsFreeState.SPEAKING, HandsFreeState.LISTENING))
    }

    // Speaking while the model writes: the first sentence opens the voice and the state is `speaking` while the turn goes on; the final speak event only finishes the
    // stream (the whole text is not spoken a second time); the session returns to listening when the voice reports it is done, never before.
    run {
        val rig = Rig(); rig.speaker.streams = true; rig.open(); rig.speak()
        val turn = rig.turns.started.single()
        turn.emit("start"); turn.emit("transcript", "text" to "hi"); turn.emit("answering", "stage" to "llm")
        turn.emit("sentence", "text" to "Prima frase.", "language" to "it", "index" to 0)
        check(rig.session.current == HandsFreeState.SPEAKING && rig.speaker.streamOpens == 1 && rig.speaker.sentences == listOf("Prima frase.")) { "${rig.session.current} ${rig.speaker.sentences}" }
        turn.emit("sentence", "text" to "Seconda frase.", "language" to "it", "index" to 1)
        check(rig.speaker.sentences == listOf("Prima frase.", "Seconda frase.") && rig.speaker.streamOpens == 1)
        turn.emit("answer", "text" to "Prima frase. Seconda frase.")
        turn.emit("speak", "text" to "Prima frase. Seconda frase.", "language" to "it", "streamed" to true)
        check(rig.speaker.finished && rig.speaker.spoken.isEmpty()) { "the stream is finished, the text is not spoken again" }
        turn.emit("done"); turn.listener.ended()
        check(rig.session.current == HandsFreeState.SPEAKING) { "done of the turn does not end the voice" }
        rig.speaker.done!!.invoke(null)
        check(rig.session.current == HandsFreeState.LISTENING)
    }

    // The voice fails in the middle of a streamed answer: the earlier sentences are not lost or repeated. The turn never opens a second stream for its later
    // sentences and its final speak event never reads the whole answer again; the next turn streams normally.
    run {
        val rig = Rig(); rig.speaker.streams = true; rig.open(); rig.speak()
        val turn = rig.turns.started.single()
        turn.emit("answering"); turn.emit("sentence", "text" to "Prima frase.", "language" to "it", "index" to 0)
        check(rig.session.current == HandsFreeState.SPEAKING && rig.speaker.streamOpens == 1)
        rig.speaker.done!!.invoke("The voice stopped.")
        check(rig.session.current == HandsFreeState.LISTENING)
        turn.emit("sentence", "text" to "Seconda frase.", "language" to "it", "index" to 1)
        check(rig.speaker.streamOpens == 1 && rig.session.current == HandsFreeState.LISTENING) { "no second stream in the same turn: opens=${rig.speaker.streamOpens}" }
        turn.emit("speak", "text" to "Prima frase. Seconda frase.", "language" to "it", "streamed" to true)
        check(rig.speaker.spoken.isEmpty() && rig.session.current == HandsFreeState.LISTENING) { "the whole answer is not spoken again: ${rig.speaker.spoken}" }
        turn.emit("done"); turn.listener.ended()
        check(rig.session.current == HandsFreeState.LISTENING)
        rig.capture.feed(SyntheticPcm.speech(SyntheticPcm.seconds(0.8)) + SyntheticPcm.noise(SyntheticPcm.seconds(1.2), 30, 5))
        val next = rig.turns.started.last()
        check(rig.turns.started.size == 2) { "the next utterance is a new turn" }
        next.emit("answering"); next.emit("sentence", "text" to "Nuova risposta pronta.", "language" to "it", "index" to 0)
        check(rig.speaker.streamOpens == 2 && rig.speaker.sentences.last() == "Nuova risposta pronta.") { "the next turn streams again: ${rig.speaker.sentences}" }
    }

    // A voice that cannot stream is left alone: the whole answer is spoken from the speak event, as before.
    run {
        val rig = Rig(); rig.open(); rig.speak()
        val turn = rig.turns.started.single()
        turn.emit("answering"); turn.emit("sentence", "text" to "Prima frase.", "language" to "it")
        check(rig.session.current == HandsFreeState.ANSWERING && rig.speaker.spoken.isEmpty())
        turn.emit("speak", "text" to "Prima frase. Seconda frase.", "language" to "it", "streamed" to true)
        check(rig.speaker.spoken == listOf("it:Prima frase. Seconda frase.") && rig.session.current == HandsFreeState.SPEAKING)
    }

    // Barge-in while the answer is read and still written: the voice stops and so does the model run (the turn is cancelled), then the next utterance is a new turn.
    run {
        val rig = Rig(); rig.speaker.streams = true; rig.open(); rig.speak()
        val first = rig.turns.started.single()
        first.emit("answering"); first.emit("sentence", "text" to "Una frase lunga abbastanza.", "language" to "it")
        check(rig.session.current == HandsFreeState.SPEAKING)
        rig.capture.feed(SyntheticPcm.speech(SyntheticPcm.seconds(0.4)))
        check(rig.speaker.stops == 1 && first.cancelled && rig.session.current == HandsFreeState.LISTENING) { "stops=${rig.speaker.stops} cancelled=${first.cancelled} ${rig.session.current}" }
        first.emit("sentence", "text" to "Frase tardiva dopo lo stop.", "language" to "it")
        check(rig.speaker.sentences == listOf("Una frase lunga abbastanza.")) { "a stale turn never speaks: ${rig.speaker.sentences}" }
        rig.capture.feed(SyntheticPcm.speech(SyntheticPcm.seconds(0.8)) + SyntheticPcm.noise(SyntheticPcm.seconds(1.2), 30, 5))
        check(rig.turns.started.size == 2 && rig.session.current == HandsFreeState.TRANSCRIBING)
    }

    // The stage fails after some sentences were spoken (the run was cut): the voice stops, the failure is shown, listening goes on. Stop ends the voice and the turn.
    run {
        val rig = Rig(); rig.speaker.streams = true; rig.open(); rig.speak()
        val turn = rig.turns.started.single()
        turn.emit("answering"); turn.emit("sentence", "text" to "Una frase che viene letta.", "language" to "it")
        turn.emit("failed", "stage" to "llm", "code" to "ANSWER_FAILED", "message" to "The answer was interrupted.")
        check(rig.speaker.stops == 1 && rig.session.current == HandsFreeState.LISTENING && rig.out.last.second == "The answer was interrupted.")
        val rig2 = Rig(); rig2.speaker.streams = true; rig2.open(); rig2.speak()
        val live = rig2.turns.started.single()
        live.emit("answering"); live.emit("sentence", "text" to "Una frase che viene letta.", "language" to "it")
        rig2.session.stop()
        check(rig2.speaker.stops >= 1 && live.cancelled && rig2.session.current == HandsFreeState.IDLE)
    }

    // Barge-in: speech while speaking stops the voice at once and the next utterance is a new turn.
    run {
        val rig = Rig(); rig.open(); rig.speak()
        val first = rig.turns.started.single()
        first.emit("answering"); first.emit("speak", "text" to "long answer", "language" to "en"); first.emit("done"); first.listener.ended()
        check(rig.session.current == HandsFreeState.SPEAKING)
        rig.capture.feed(SyntheticPcm.speech(SyntheticPcm.seconds(0.4)))
        check(rig.speaker.stops == 1 && rig.session.current == HandsFreeState.LISTENING) { "speech detected while speaking stops the voice" }
        rig.capture.feed(SyntheticPcm.speech(SyntheticPcm.seconds(0.8)) + SyntheticPcm.noise(SyntheticPcm.seconds(1.2), 30, 5))
        check(rig.turns.started.size == 2 && rig.session.current == HandsFreeState.TRANSCRIBING)
    }

    // A mere speech start never cancels the turn in flight. A complete, substantial utterance (>= 600 ms voiced) replaces it; late events
    // of the old turn change nothing. A blip (< 400 ms voiced) is dropped before the STT; one between 400 and 600 ms is kept out of a running turn.
    run {
        val lines = CopyOnWriteArrayList<String>()
        val rig = Rig(); val session = HandsFreeSession(rig.capture, rig.turns, rig.speaker, rig.out, clock = { rig.nanos }, log = { lines += it })
        session.start("it", "{}"); rig.capture.feed(rig.quiet); rig.speak()
        val old = rig.turns.started.single(); old.emit("start"); old.emit("transcribing")
        rig.capture.feed(SyntheticPcm.speech(SyntheticPcm.seconds(0.4)))
        check(!old.cancelled && session.current == HandsFreeState.TRANSCRIBING) { "speech start does not cancel the turn in flight" }
        rig.capture.feed(SyntheticPcm.noise(SyntheticPcm.seconds(1.2), 30, 5))
        check(!old.cancelled && rig.turns.started.size == 1 && session.current == HandsFreeState.TRANSCRIBING) { "a short fragment is dropped, the turn goes on: ${lines.takeLast(3)}" }
        rig.capture.feed(SyntheticPcm.speech(SyntheticPcm.seconds(0.5)) + SyntheticPcm.noise(SyntheticPcm.seconds(1.2), 30, 5))
        check(!old.cancelled && rig.turns.started.size == 1) { "an utterance under 600 ms voiced does not replace the turn: ${lines.takeLast(3)}" }
        rig.capture.feed(SyntheticPcm.speech(SyntheticPcm.seconds(0.9)) + SyntheticPcm.noise(SyntheticPcm.seconds(1.2), 30, 5))
        check(old.cancelled && rig.turns.started.size == 2 && !rig.turns.started[1].cancelled && session.current == HandsFreeState.TRANSCRIBING) { "a substantial utterance replaces the turn" }
        old.emit("cancelled", "stage" to "stt"); old.listener.ended()
        check(rig.out.events.last() == "cancelled") { "the cancelled event (with its stage) reaches the page" }
        old.emit("speak", "text" to "stale"); old.emit("failed", "message" to "stale")
        check(rig.speaker.spoken.isEmpty() && session.current == HandsFreeState.TRANSCRIBING) { "a superseded turn never speaks or changes the state" }
        // During answering too: a blip keeps the turn, a substantial utterance replaces it.
        val second = rig.turns.started[1]; second.emit("answering")
        check(session.current == HandsFreeState.ANSWERING)
        rig.capture.feed(SyntheticPcm.speech(SyntheticPcm.seconds(0.3)) + SyntheticPcm.noise(SyntheticPcm.seconds(1.2), 30, 5))
        check(!second.cancelled && session.current == HandsFreeState.ANSWERING && rig.turns.started.size == 2) { "a blip while answering keeps the turn" }
        rig.capture.feed(SyntheticPcm.speech(SyntheticPcm.seconds(1.0)) + SyntheticPcm.noise(SyntheticPcm.seconds(1.2), 30, 5))
        check(second.cancelled && rig.turns.started.size == 3)
    }

    // A short fragment while listening never reaches the STT; a NO_SPEECH failure is logged, not shown.
    run {
        val rig = Rig(); rig.open()
        rig.capture.feed(SyntheticPcm.speech(SyntheticPcm.seconds(0.3)) + SyntheticPcm.noise(SyntheticPcm.seconds(1.2), 30, 5))
        check(rig.turns.started.isEmpty() && rig.session.current == HandsFreeState.LISTENING) { "a blip starts no turn" }
        rig.speak()
        rig.turns.started.single().emit("failed", "stage" to "stt", "code" to "NO_SPEECH", "message" to "No speech was recognised in the recording.")
        check(rig.out.last == (HandsFreeState.LISTENING to null)) { "NO_SPEECH shows no error: ${rig.out.last}" }
    }

    // Half-duplex: without echo cancellation the phone's own voice (loud on the microphone) neither barges in nor becomes an utterance, nor
    // in the 300 ms after the player really ended; then listening works again.
    run {
        val lines = CopyOnWriteArrayList<String>()
        val capture = FakeCapture().apply { echoCancellation = false }; val turns = FakeTurns(); val speaker = FakeSpeaker(); val out = Recorder()
        val session = HandsFreeSession(capture, turns, speaker, out, log = { lines += it })
        session.start("it", "{}"); capture.feed(SyntheticPcm.noise(SyntheticPcm.seconds(1.0), 30))
        check(lines.any { it == "echo cancel: unavailable -> barge-in off" }) { "the decision is logged once: $lines" }
        capture.feed(SyntheticPcm.speech(SyntheticPcm.seconds(1.0)) + SyntheticPcm.noise(SyntheticPcm.seconds(1.2), 30, 5))
        val turn = turns.started.single(); turn.emit("answering"); turn.emit("speak", "text" to "long answer", "language" to "it"); turn.emit("done"); turn.listener.ended()
        check(session.current == HandsFreeState.SPEAKING)
        capture.feed(SyntheticPcm.speech(SyntheticPcm.seconds(3.0), 20000))
        check(speaker.stops == 0 && session.current == HandsFreeState.SPEAKING) { "own voice does not barge in without echo cancellation" }
        speaker.done!!.invoke(null)
        check(session.current == HandsFreeState.LISTENING)
        capture.feed(SyntheticPcm.speech(SyntheticPcm.seconds(0.25), 20000)) // the tail of the echo, inside 300 ms of the end of playback
        capture.feed(SyntheticPcm.noise(SyntheticPcm.seconds(1.2), 30, 5))
        check(turns.started.size == 1) { "the echo tail starts no utterance: ${lines.takeLast(3)}" }
        capture.feed(SyntheticPcm.speech(SyntheticPcm.seconds(1.0)) + SyntheticPcm.noise(SyntheticPcm.seconds(1.2), 30, 5))
        check(turns.started.size == 2 && session.current == HandsFreeState.TRANSCRIBING) { "the person is heard again after the tail" }
    }

    // With echo cancellation verified (the capture reports it) barge-in is on and logged.
    run {
        val lines = CopyOnWriteArrayList<String>()
        val capture = FakeCapture(); val turns = FakeTurns(); val speaker = FakeSpeaker()
        val session = HandsFreeSession(capture, turns, speaker, Recorder(), log = { lines += it })
        session.start("it", "{}"); capture.feed(SyntheticPcm.noise(SyntheticPcm.seconds(1.0), 30))
        check(lines.any { it == "echo cancel: attached -> barge-in on" }) { "$lines" }
        capture.feed(SyntheticPcm.speech(SyntheticPcm.seconds(1.0)) + SyntheticPcm.noise(SyntheticPcm.seconds(1.2), 30, 5))
        val turn = turns.started.single(); turn.emit("answering"); turn.emit("speak", "text" to "x", "language" to "it")
        capture.feed(SyntheticPcm.speech(SyntheticPcm.seconds(0.6)))
        check(speaker.stops == 1 && session.current == HandsFreeState.LISTENING) { "barge-in works with echo cancellation" }
    }

    // Regression: the answer was cut on a bare speech start (160 ms) and the utterance was then dropped as under 400 ms voiced, so the voice
    // stopped for nothing. Now the voice stops only once 400 ms of speech are confirmed; a blip leaves it playing.
    run {
        val lines = CopyOnWriteArrayList<String>()
        val capture = FakeCapture(); val turns = FakeTurns(); val speaker = FakeSpeaker()
        val session = HandsFreeSession(capture, turns, speaker, Recorder(), log = { lines += it })
        session.start("it", "{}"); capture.feed(SyntheticPcm.noise(SyntheticPcm.seconds(1.0), 30))
        capture.feed(SyntheticPcm.speech(SyntheticPcm.seconds(1.0)) + SyntheticPcm.noise(SyntheticPcm.seconds(1.2), 30, 5))
        val turn = turns.started.single(); turn.emit("answering"); turn.emit("speak", "text" to "x", "language" to "it")
        capture.feed(SyntheticPcm.speech(SyntheticPcm.seconds(0.3)) + SyntheticPcm.noise(SyntheticPcm.seconds(1.2), 30, 5))
        check(lines.any { it == "speech start in speaking" } && lines.any { it.startsWith("utterance dropped") }) { "the blip was heard and dropped: $lines" }
        check(speaker.stops == 0 && session.current == HandsFreeState.SPEAKING) { "a dropped blip never stops the voice: stops=${speaker.stops}" }
        capture.feed(SyntheticPcm.speech(SyntheticPcm.seconds(0.6)))
        check(speaker.stops == 1 && session.current == HandsFreeState.LISTENING && lines.any { it == "speech confirmed in speaking" }) { "confirmed speech stops it: $lines" }
    }

    // A failed turn names its stage to the page and the loop goes on listening with the reason.
    run {
        val rig = Rig(); rig.open(); rig.speak()
        rig.turns.started.single().emit("failed", "stage" to "stt", "message" to "No speech was recognised in the recording.")
        check(rig.out.last == (HandsFreeState.LISTENING to "No speech was recognised in the recording.") && rig.turns.started.size == 1)
    }

    // No voice for the language: the answer is not read, the page is told.
    run {
        val rig = Rig(); rig.open(); rig.speaker.accept = false; rig.speak()
        val turn = rig.turns.started.single(); turn.emit("answering"); turn.emit("speak", "text" to "x", "language" to "xx")
        check(rig.out.last.first == HandsFreeState.LISTENING && rig.out.last.second!!.contains("No voice"))
    }

    // The phone has no voice engine: the page is told when listening starts and again when an answer cannot be read, with the in-app remedy.
    run {
        val rig = Rig(); rig.speaker.reason = Speaker.NO_VOICE; rig.speaker.accept = false; rig.open()
        check(rig.out.states.first().second == Speaker.NO_VOICE && rig.out.extras.first()["voiceAvailable"] == false) { "start announces that nothing can speak: ${rig.out.states.toList()}" }
        rig.speak()
        val turn = rig.turns.started.single(); turn.emit("answering"); turn.emit("speak", "text" to "x", "language" to "it")
        check(rig.out.last == (HandsFreeState.LISTENING to Speaker.NO_VOICE)) { "the unreadable answer is explained, not skipped silently" }
        check(!Speaker.NO_VOICE.contains("oogle") && !Speaker.NO_VOICE.contains("Android settings")) { "no vendor or settings route" }
    }

    // The voice reports it cannot speak after accepting: the loop returns to listening with the reason.
    run {
        val rig = Rig(); rig.open(); rig.speak()
        val turn = rig.turns.started.single(); turn.emit("answering"); turn.emit("speak", "text" to "x", "language" to "xx")
        rig.speaker.done!!.invoke("No voice is installed for xx.")
        check(rig.out.last == (HandsFreeState.LISTENING to "No voice is installed for xx."))
    }

    // A stream that ends without a terminal event does not leave the loop stuck.
    run {
        val rig = Rig(); rig.open(); rig.speak()
        rig.turns.started.single().listener.ended()
        check(rig.session.current == HandsFreeState.LISTENING)
    }

    // Stop: idle, microphone released, turn cancelled, voice stopped, later audio ignored, restart works.
    run {
        val rig = Rig(); rig.open(); rig.speak()
        val turn = rig.turns.started.single(); turn.emit("answering"); turn.emit("speak", "text" to "a", "language" to "en")
        rig.session.stop()
        check(rig.session.current == HandsFreeState.IDLE && turn.cancelled && rig.speaker.stops == 1 && rig.capture.stops == 1)
        val sink = rig.capture.sink!!
        sink.audio(SyntheticPcm.speech(SyntheticPcm.seconds(1.0))); sink.audio(SyntheticPcm.noise(SyntheticPcm.seconds(2.0), 30))
        check(rig.turns.started.size == 1 && rig.session.current == HandsFreeState.IDLE)
        rig.session.stop(); check(rig.capture.stops == 1) { "stop is idempotent" }
        rig.session.start("en", "{}"); rig.capture.feed(rig.quiet)
        check(rig.session.current == HandsFreeState.LISTENING)
        rig.session.start("en", "{}"); check(rig.out.states.count { it.first == HandsFreeState.LISTENING } == 3 && rig.capture.sink != null) { "a second start only re-announces the state" }
    }

    // Capture failures: not visible, permission revoked, microphone unavailable, microphone muted. Always ERROR, always released.
    run {
        val rig = Rig(); rig.open()
        rig.capture.sink!!.failed("Open NodeLLM on the phone to use the microphone.")
        check(rig.out.last == (HandsFreeState.ERROR to "Open NodeLLM on the phone to use the microphone.") && rig.capture.stops == 1)
        rig.session.start("en", "{}"); rig.capture.feed(rig.quiet); check(rig.session.current == HandsFreeState.LISTENING) { "start after an error" }
        val unavailable = Rig(); unavailable.capture.failStart = "The microphone is silenced or in use by another app."
        unavailable.session.start("en", "{}")
        check(unavailable.out.last.first == HandsFreeState.ERROR && unavailable.capture.stops == 1)
        // Digital silence: after signal the hands-free limit is 20 s (idle listening has pauses, a noise-gated microphone is exactly zero between words), and the route is forgotten. Without any
        // signal yet the bound is the same, so a slow start is not a verdict.
        val muted = Rig(); muted.open(); muted.capture.feed(SyntheticPcm.silence(16000 * 19))
        check(muted.session.current == HandsFreeState.LISTENING && muted.capture.routeFailures == 0) { "19 s of silence after signal is not muted" }
        muted.capture.feed(SyntheticPcm.silence(16000 * 2))
        check(muted.out.last == (HandsFreeState.ERROR to HandsFreeSession.MICROPHONE_MUTED) && muted.capture.stops == 1 && muted.capture.routeFailures == 1) { "21 s of silence after signal is muted and forgets the route" }
        val dead = Rig(); dead.session.start("it", "{}"); dead.capture.feed(SyntheticPcm.silence(16000 * 19))
        check(dead.session.current == HandsFreeState.LISTENING) { "silence before the route ever delivered signal is not counted yet" }
        dead.capture.feed(SyntheticPcm.silence(16000 * 2))
        check(dead.out.last == (HandsFreeState.ERROR to HandsFreeSession.MICROPHONE_MUTED) && dead.capture.routeFailures == 1) { "a route that never delivers is still reported, after the longer bound" }
        val running = Rig(); running.open(); running.speak(); val turn = running.turns.started.single()
        running.capture.sink!!.failed("gone")
        check(turn.cancelled && running.session.current == HandsFreeState.ERROR) { "a capture failure cancels the running turn" }
    }

    // The level is reported at most 10 times a second while listening, in dBFS of the samples since the previous report, and not after stop.
    run {
        val rig = Rig(); rig.open(); rig.out.levels.clear()
        val sink = rig.capture.sink!!
        val chunk = SyntheticPcm.noise(1600, 30) // 100 ms of quiet
        repeat(50) { sink.audio(chunk); rig.nanos += 20_000_000L } // one second of audio, a chunk every 20 ms on the fake clock
        check(rig.out.levels.size in 9..10) { "10 reports a second at most: ${rig.out.levels.size}" }
        check(rig.out.levels.all { it in -66.0..-64.0 }) { "quiet noise is about -65 dBFS: ${rig.out.levels}" }
        rig.session.stop(); val before = rig.out.levels.size
        sink.audio(chunk); rig.nanos += 1_000_000_000L; sink.audio(chunk)
        check(rig.out.levels.size == before) { "no level after stop" }
        rig.session.start("it", "{}"); rig.out.levels.clear(); rig.capture.feed(rig.quiet)
        check(rig.out.levels.isNotEmpty()) { "a new session reports its level from the first chunk" }
    }

    // Long speech: the 20 s parts of one speech are joined into one turn.
    run {
        val rig = Rig(); rig.open()
        rig.capture.feed(SyntheticPcm.speech(SyntheticPcm.seconds(45.0)) + SyntheticPcm.noise(SyntheticPcm.seconds(1.2), 30, 5), 3200)
        check(rig.turns.started.size == 1 && rig.turns.started.single().audio.durationMs in 45_000..47_000) { "one turn for 45 s: ${rig.turns.started.map { it.audio.durationMs }}" }
    }

    // The request options of the next turns can be replaced; the language hint is optional.
    run {
        val rig = Rig(); rig.open(null); rig.session.updateRequest("""{"chat":"c2"}"""); rig.speak()
        check(rig.turns.started.single().request == """{"chat":"c2"}""" && rig.turns.started.single().language == null)
    }

    // A wait from the page (approval or question on screen): the echo of the notice starts no turn, speech neither cancels nor
    // stops anything, capture keeps running; the state is WAITING with the reason; resume shows the turn state again.
    run {
        val rig = Rig(); rig.session.wait(HandsFreeWaitReason.APPROVAL)
        check(rig.out.states.isEmpty()) { "a wait without a session is ignored" }
        rig.open(); rig.session.wait(HandsFreeWaitReason.APPROVAL)
        check(rig.session.current == HandsFreeState.WAITING && rig.out.last == (HandsFreeState.WAITING to null) && rig.out.extras.last()["reason"] == "approval")
        rig.speak()
        check(rig.turns.started.isEmpty() && rig.session.current == HandsFreeState.WAITING && rig.capture.stops == 0) { "the echo of the notice starts no turn" }
        rig.session.wait(HandsFreeWaitReason.QUESTION)
        check(rig.out.last == (HandsFreeState.WAITING to null) && rig.out.extras.last()["reason"] == "question") { "a second wait changes only the reason" }
    }

    // Speech during a wait does not cancel the running turn; resume shows the turn state it kept.
    run {
        val rig = Rig(); rig.open(); rig.speak()
        val turn = rig.turns.started.single(); turn.emit("answering")
        rig.session.wait(HandsFreeWaitReason.QUESTION)
        rig.capture.feed(SyntheticPcm.speech(SyntheticPcm.seconds(0.4)))
        check(!turn.cancelled && rig.session.current == HandsFreeState.WAITING) { "speech during a wait does not cancel the turn" }
        rig.session.resume()
        check(rig.session.current == HandsFreeState.ANSWERING && rig.out.last.first == HandsFreeState.ANSWERING) { "resume restores the turn state" }
        turn.emit("failed", "message" to "stopped") // the loop goes on listening
        check(rig.session.current == HandsFreeState.LISTENING)
    }

    // Barge-in is suppressed while waiting: the voice keeps speaking; after resume, speech stops it as usual.
    run {
        val rig = Rig(); rig.open(); rig.speak()
        val turn = rig.turns.started.single(); turn.emit("answering"); turn.emit("speak", "text" to "a", "language" to "en")
        rig.session.wait(HandsFreeWaitReason.APPROVAL)
        rig.capture.feed(SyntheticPcm.speech(SyntheticPcm.seconds(0.4)))
        check(rig.speaker.stops == 0 && rig.session.current == HandsFreeState.WAITING) { "no barge-in during a wait" }
        rig.session.resume()
        check(rig.session.current == HandsFreeState.SPEAKING)
        rig.capture.feed(rig.quiet)
        rig.capture.feed(SyntheticPcm.speech(SyntheticPcm.seconds(0.6)))
        check(rig.speaker.stops == 1 && rig.session.current == HandsFreeState.LISTENING) { "barge-in works again after resume" }
    }

    // A wait does not forget the learned noise floor: a soft answer right after resume (no quiet first) still starts a turn.
    // Without the floor the first 200 ms after resume would be calibrated on the speech itself and the speech would be lost.
    run {
        val rig = Rig(); rig.open(); rig.session.wait(HandsFreeWaitReason.APPROVAL); rig.session.resume()
        rig.capture.feed(SyntheticPcm.speech(SyntheticPcm.seconds(1.0), amplitude = 2000) + SyntheticPcm.noise(SyntheticPcm.seconds(1.2), 30, 5))
        check(rig.turns.started.size == 1) { "soft speech right after resume starts a turn" }
    }

    // Resume makes the next speech a normal turn; a resume without a wait changes nothing.
    run {
        val rig = Rig(); rig.open(); rig.session.resume(); check(rig.out.states.size == 1)
        rig.session.wait(HandsFreeWaitReason.QUESTION); rig.session.resume()
        check(rig.session.current == HandsFreeState.LISTENING && rig.out.last.first == HandsFreeState.LISTENING)
        rig.speak()
        check(rig.turns.started.size == 1) { "after resume, speech starts a turn" }
    }

    // Speech that began during a wait and runs on past resume is dropped with its tail: it never becomes a turn.
    run {
        val rig = Rig(); rig.open(); rig.session.wait(HandsFreeWaitReason.APPROVAL)
        rig.capture.feed(SyntheticPcm.speech(SyntheticPcm.seconds(1.0)))
        rig.session.resume()
        rig.capture.feed(rig.quiet)
        check(rig.turns.started.isEmpty() && rig.session.current == HandsFreeState.LISTENING) { "a tail of speech from the wait starts no turn" }
    }

    // Stop during a wait releases the microphone and clears the wait; a restart listens normally.
    run {
        val rig = Rig(); rig.open(); rig.speak()
        val turn = rig.turns.started.single(); turn.emit("answering")
        rig.session.wait(HandsFreeWaitReason.APPROVAL)
        rig.session.stop()
        check(rig.session.current == HandsFreeState.IDLE && rig.out.last.first == HandsFreeState.IDLE && turn.cancelled && rig.capture.stops == 1) { "stop during a wait releases the microphone" }
        rig.session.start("it", "{}"); rig.capture.feed(rig.quiet)
        check(rig.session.current == HandsFreeState.LISTENING) { "stop clears the wait" }
    }

    // A split part never waits for an unrelated utterance: after a 20 s split with a short tail, the next speech is its own turn.
    run {
        for (tenths in 200..204) for (extra in 0..4) {
            val rig = Rig(); rig.open()
            rig.capture.feed(SyntheticPcm.speech(SyntheticPcm.seconds(tenths / 10.0 + extra * 0.02)) + rig.quiet + rig.quiet)
            rig.speak(1.0)
            val last = rig.turns.started.last()
            check(last.audio.durationMs < 4000) { "the next turn carries no earlier split part: ${last.audio.durationMs} ms" }
        }
    }
    // Far-field speech on a route without gain control (VOICE_RECOGNITION on the test phone: room peak 25-89 of 32767, phone on a desk) sits
    // near -50 dBFS RMS. It must open a turn and the run must log what the microphone delivers, so a deaf run says why.
    run {
        val lines = CopyOnWriteArrayList<String>()
        val capture = FakeCapture(); val turns = FakeTurns(); val out = Recorder(); var nanos = 0L
        val session = HandsFreeSession(capture, turns, FakeSpeaker(), out, clock = { nanos }, log = { lines += it })
        session.start("it", "{}")
        val room = SyntheticPcm.noise(SyntheticPcm.seconds(0.5), 30, 7)
        for (i in 0 until 6) { capture.feed(room); nanos += 500_000_000L }
        val farField = SyntheticPcm.speech(SyntheticPcm.seconds(1.2), 400)
        val peak = farField.maxOf { kotlin.math.abs(it.toInt()) }
        check(peak in 150..800) { "the far-field signal is quiet like the phone's microphone: peak $peak" }
        capture.feed(farField + SyntheticPcm.noise(SyntheticPcm.seconds(1.2), 40, 9))
        check(turns.started.size == 1 && session.current == HandsFreeState.TRANSCRIBING) { "quiet speech starts a turn: ${lines.takeLast(4)}" }
        check(lines.any { it.startsWith("listening state=listening") && "voiced>=" in it && "peak=" in it }) { "the listening run reports levels and the voiced threshold: $lines" }
        check(lines.any { it.startsWith("utterance ") } && lines.any { it.startsWith("speech start") }) { "speech start and utterance are logged: $lines" }
    }
    println("HandsFreeSessionChecks OK")
}
