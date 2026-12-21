package nodellm.gateway

import nodellm.core.*
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** An answer stage whose run the test controls; records when it was started and whether the STT job had ended by then. */
private class Answers(private val sttEnded: () -> Boolean, private val outcome: () -> VoiceAnswerState = { VoiceAnswerState(true, true, "It is 42.") }) : VoiceAnswerStage {
    val started = AtomicInteger()
    val startedAfterStt = AtomicBoolean(true)
    val transcripts = CopyOnWriteArrayList<String>()
    val cancelled = AtomicBoolean(false)
    @Volatile var running = false
    val languages = CopyOnWriteArrayList<String>()
    override fun start(transcript: String, language: String): VoiceAnswerRun {
        languages += language
        started.incrementAndGet(); transcripts += transcript
        if (!sttEnded()) startedAfterStt.set(false)
        return object : VoiceAnswerRun {
            override val id = "run-1"
            override fun cancel() { cancelled.set(true) }
            override fun poll() = if (running && !cancelled.get()) VoiceAnswerState(false, false) else if (cancelled.get()) VoiceAnswerState(true, false, cancelled = true) else outcome()
        }
    }
}

private fun drain(turn: VoiceTurn): List<VoiceEvent> {
    val events = ArrayList<VoiceEvent>()
    val deadline = System.nanoTime() + 20_000_000_000L
    while (events.none { it.terminal }) { check(System.nanoTime() < deadline) { "turn did not end: ${events.map { it.name }}" }; events += turn.pull(20) }
    check(turn.pull(1).isEmpty() && turn.ended) { "nothing after the terminal event" }
    return events
}

fun main() {
    val master = Identity("master", "native", Role.MASTER, Scopes.user)
    val keys = KeyRegistry()
    val client = keys.authenticate(keys.issue(master, Channel.NATIVE, "client", Scopes.user).secret)!!
    val other = keys.authenticate(keys.issue(master, Channel.NATIVE, "other", Scopes.user).secret)!!

    // Full chain, strictly sequential: events in order, the LLM stage starts only after the STT job ended with the transcript.
    run {
        val stt = FakeSpeech { _, _ -> Thread.sleep(150); Transcription("  what is six times seven ", "en", 1200, 150) }
        JobEngine(PriorityScheduler(QueuePolicy()), null).use { jobs ->
            val job = SpeechService(jobs, fakeHolder(stt)).submit(client, utterance(1f))
            val answers = Answers({ job.outcome() != null })
            val events = drain(VoiceTurn("t1", job, answers))
            check(events.map { it.name }.collapsed() == listOf("start", "transcribing", "transcript", "answering", "answer", "speak", "done")) { "event order: ${events.map { it.name }}" }
            check(answers.started.get() == 1 && answers.startedAfterStt.get()) { "the LLM stage starts once, after STT completed" }
            check(answers.languages.single() == "en") { "the transcript language reaches the answer stage" }
            check(answers.transcripts.single() == "what is six times seven") { "the transcript, trimmed, is the user turn: ${answers.transcripts}" }
            check(events.first { it.name == "transcript" }.data["language"] == "en" && events.first { it.name == "speak" }.data["text"] == "It is 42.")
            check(events.first { it.name == "answering" }.data["stage"] == "llm")
        }
    }

    // Speaking while the model writes (18 Dec 2026): the completed sentences of the visible text are announced as `sentence` events while the run goes on, in order,
    // never reasoning or tool-call text (the run reports visible prose only); the final speak event says `streamed` and carries the whole text; a run that
    // arrives whole is not announced sentence by sentence (the client speaks it from `speak`, as before).
    run {
        val stt = FakeSpeech { _, _ -> Transcription("ciao", "it", 500, 10) }
        JobEngine(PriorityScheduler(QueuePolicy()), null).use { jobs ->
            val job = SpeechService(jobs, fakeHolder(stt)).submit(client, utterance(1f))
            val steps = java.util.concurrent.ConcurrentLinkedQueue(listOf("", "Certo, ora controllo", "Certo, ora controllo il calendario. Poi", "Certo, ora controllo il calendario. Poi ti dico tutto quello che trovo. Un'altra"))
            val final = "Certo, ora controllo il calendario. Poi ti dico tutto quello che trovo. Un'altra frase conclusiva qui."
            val run = object : VoiceAnswerRun {
                override val id = "run-s"; override fun cancel() {}
                override fun poll(): VoiceAnswerState { val next = steps.poll() ?: return VoiceAnswerState(true, true, final); return VoiceAnswerState(false, false, visible = next) }
            }
            val events = drain(VoiceTurn("t-stream", job) { _, _ -> run })
            check(events.map { it.name }.collapsed() == listOf("start", "transcribing", "transcript", "answering", "sentence", "sentence", "sentence", "answer", "speak", "done")) { "${events.map { it.name }}" }
            val sentences = events.filter { it.name == "sentence" }
            check(sentences.map { it.data["text"] } == listOf("Certo, ora controllo il calendario.", "Poi ti dico tutto quello che trovo.", "Un'altra frase conclusiva qui.")) { "${sentences.map { it.data["text"] }}" }
            check(sentences.map { it.data["index"] } == listOf(0, 1, 2) && sentences.all { it.data["language"] == "it" })
            val speak = events.first { it.name == "speak" }
            check(speak.data["streamed"] == true && speak.data["text"] == final)
            check(events.indexOfFirst { it.name == "sentence" } < events.indexOfFirst { it.name == "answer" })
        }
        JobEngine(PriorityScheduler(QueuePolicy()), null).use { jobs ->
            // Several model turns (a tool step, a draft that was replaced, an empty snapshot between turns): each turn has its own cutter, empty snapshots change nothing,
            // the rest of the final answer is still spoken, and a sentence that was read is never read twice.
            fun turns(steps: List<Pair<String, String>>, final: String): List<VoiceEvent> {
                val job = SpeechService(jobs, fakeHolder(stt)).submit(client, utterance(1f))
                val queue = java.util.concurrent.ConcurrentLinkedQueue(steps)
                val run = object : VoiceAnswerRun {
                    override val id = "run-m"; override fun cancel() {}
                    override fun poll(): VoiceAnswerState { val next = queue.poll() ?: return VoiceAnswerState(true, true, final); return VoiceAnswerState(false, false, visible = next.second, turn = next.first) }
                }
                return drain(VoiceTurn("t-turns", job) { _, _ -> run })
            }
            fun List<VoiceEvent>.spoken() = filter { it.name == "sentence" }.map { it.data["text"] }
            run {
                val events = turns(listOf("j1" to "", "j1" to "Cerco subito sul web per te. Un attimo", "" to "", "j2" to "", "j2" to "Ecco il risultato che ho trovato. Fine della"),
                    "Ecco il risultato che ho trovato. Fine della risposta qui.")
                check(events.spoken() == listOf("Cerco subito sul web per te.", "Ecco il risultato che ho trovato.", "Fine della risposta qui.")) { "tool step then answer: ${events.spoken()}" }
                check(events.first { it.name == "speak" }.data["streamed"] == true)
            }
            run { // the snapshot goes empty or shorter in the middle of a turn: nothing is lost or repeated
                val events = turns(listOf("j1" to "Prima frase completa qui. Seconda", "j1" to "", "j1" to "Prima", "j1" to "Prima frase completa qui. Seconda frase abbastanza lunga. Terza"),
                    "Prima frase completa qui. Seconda frase abbastanza lunga. Terza frase finale.")
                check(events.spoken() == listOf("Prima frase completa qui.", "Seconda frase abbastanza lunga.", "Terza frase finale.")) { "non-monotonic snapshots: ${events.spoken()}" }
            }
            run { // the final answer differs from the draft that was read: the unspoken sentences follow, the spoken one is not repeated
                val events = turns(listOf("j1" to "Questa è la bozza della risposta. Seconda parte della"),
                    "Questa è la bozza della risposta. Ora la versione corretta e completa. Ultima frase finale.")
                check(events.spoken() == listOf("Questa è la bozza della risposta.", "Ora la versione corretta e completa.", "Ultima frase finale.")) { "extended: ${events.spoken()}" }
                val replaced = turns(listOf("j1" to "Questa è la bozza della risposta. Seconda parte della"), "Risposta del tutto diversa e completa. Questa è la bozza della risposta. Fine finale del testo.")
                check(replaced.spoken() == listOf("Questa è la bozza della risposta.", "Risposta del tutto diversa e completa.", "Fine finale del testo.")) { "replaced: ${replaced.spoken()}" }
                check(replaced.first { it.name == "speak" }.data["streamed"] == true)
            }
        }
        // Cancelled while sentences were already announced: no further sentence, no answer, the cancel names the llm stage.
        JobEngine(PriorityScheduler(QueuePolicy()), null).use { jobs ->
            val job = SpeechService(jobs, fakeHolder(stt)).submit(client, utterance(1f))
            val cancelled = AtomicBoolean(false)
            val run = object : VoiceAnswerRun {
                override val id = "run-c"; override fun cancel() { cancelled.set(true) }
                override fun poll() = if (cancelled.get()) VoiceAnswerState(true, false, cancelled = true) else VoiceAnswerState(false, false, visible = "Prima frase già scritta. Seconda in corso")
            }
            val turn = VoiceTurn("t-cancel", job) { _, _ -> run }
            val events = ArrayList<VoiceEvent>()
            val deadline = System.nanoTime() + 20_000_000_000L
            while (events.none { it.name == "sentence" }) { check(System.nanoTime() < deadline); events += turn.pull(20) }
            turn.cancel()
            while (events.none { it.terminal }) { check(System.nanoTime() < deadline); events += turn.pull(20) }
            check(events.last().name == "cancelled" && events.last().data["stage"] == "llm" && events.none { it.name == "answer" || it.name == "speak" }) { "${events.map { it.name }}" }
            check(events.count { it.name == "sentence" } == 1) { "only the sentence completed before the cancel was announced" }
        }
    }

    // The speak event says which voice speaks: with an active voice model `audio: "node"` plus voice and speed (TtsService.speakHint),
    // otherwise no such fields (the client uses its own voices). The hint never changes the order: it is only data on the same event.
    run {
        JobEngine(PriorityScheduler(QueuePolicy()), null).use { jobs ->
            val hint = TtsService(jobs, fakeTtsHolder(FakeTts())).speakHint()
            check(hint["audio"] == "node" && hint["voice"] is String && (hint["speed"] as Float) > 0f) { "node voice hint: $hint" }
            check(TtsService(jobs, fakeTtsHolder(FakeTts(), present = { false })).speakHint().isEmpty()) { "no voice model, no hint" }
            val stt = FakeSpeech()
            for ((extra, expected) in listOf(hint to "node", emptyMap<String, Any?>() to null)) {
                val job = SpeechService(jobs, fakeHolder(stt)).submit(client, utterance(1f))
                val events = drain(VoiceTurn("h", job, Answers({ true })).also { it.nodeVoice = { extra } })
                val speak = events.single { it.name == "speak" }
                check(speak.data["audio"] == expected && speak.data["text"] == "It is 42." && speak.data["language"] != null) { "speak fields: ${speak.data}" }
                if (expected != null) check(speak.data["voice"] == hint["voice"] && speak.data["speed"] == hint["speed"]) { "voice and speed: ${speak.data}" }
                check(events.map { it.name }.collapsed() == listOf("start", "transcribing", "transcript", "answering", "answer", "speak", "done")) { "order unchanged: ${events.map { it.name }}" }
            }
        }
    }

    // STT failure: the LLM stage is never started; the failure names the stage.
    run {
        val stt = FakeSpeech { _, _ -> throw IllegalStateException("engine broke") }
        JobEngine(PriorityScheduler(QueuePolicy()), null).use { jobs ->
            val answers = Answers({ true })
            val events = drain(VoiceTurn("t2", SpeechService(jobs, fakeHolder(stt)).submit(client, utterance(1f)), answers))
            check(events.last().name == "failed" && events.last().data["stage"] == "stt" && answers.started.get() == 0) { "STT failure stops the chain: $events" }
            check(events.none { it.name in setOf("transcript", "answering", "speak") })
        }
    }

    // Silence (empty transcript) stops the chain at stt as well.
    run {
        val stt = FakeSpeech { _, _ -> Transcription("   ", "en", 500, 5) }
        JobEngine(PriorityScheduler(QueuePolicy()), null).use { jobs ->
            val answers = Answers({ true })
            val events = drain(VoiceTurn("t3", SpeechService(jobs, fakeHolder(stt)).submit(client, utterance(1f)), answers))
            check(events.last().data["code"] == "NO_SPEECH" && events.last().data["stage"] == "stt" && answers.started.get() == 0)
        }
    }

    // Cancel while STT is queued: stage stt, no LLM, the engine never saw the audio.
    run {
        val stt = FakeSpeech()
        JobEngine(PriorityScheduler(QueuePolicy()), null).use { jobs ->
            val blocker = Blocker(jobs, other)
            val answers = Answers({ true })
            val turn = VoiceTurn("t4", SpeechService(jobs, fakeHolder(stt)).submit(client, utterance(1f)), answers)
            check(turn.pull(10).map { it.name } == listOf("start", "transcribing"))
            turn.cancel()
            val events = drain(turn)
            check(events.last().name == "cancelled" && events.last().data["stage"] == "stt") { "cancel at stt: $events" }
            blocker.release()
            check(answers.started.get() == 0 && stt.calls.isEmpty())
        }
    }

    // Cancel while STT runs.
    run {
        val stt = FakeSpeech { _, self -> self.hold() }
        JobEngine(PriorityScheduler(QueuePolicy()), null).use { jobs ->
            val answers = Answers({ true })
            val turn = VoiceTurn("t5", SpeechService(jobs, fakeHolder(stt)).submit(client, utterance(1f)), answers)
            turn.pull(10); check(stt.running.await(10, java.util.concurrent.TimeUnit.SECONDS))
            turn.cancel()
            val events = drain(turn)
            check(events.last().name == "cancelled" && events.last().data["stage"] == "stt" && answers.started.get() == 0) { "cancel during stt: $events" }
        }
    }

    // Cancel while the LLM runs: the run is cancelled, the answer is never announced for speaking.
    run {
        val stt = FakeSpeech()
        JobEngine(PriorityScheduler(QueuePolicy()), null).use { jobs ->
            val job = SpeechService(jobs, fakeHolder(stt)).submit(client, utterance(1f))
            val answers = Answers({ job.outcome() != null }).also { it.running = true }
            val turn = VoiceTurn("t6", job, answers)
            val seen = ArrayList<VoiceEvent>()
            while (seen.none { it.name == "answering" }) seen += turn.pull(50)
            turn.cancel()
            seen += drain(turn)
            check(seen.last().name == "cancelled" && seen.last().data["stage"] == "llm" && answers.cancelled.get()) { "cancel during llm: ${seen.map { it.name }}" }
            check(seen.none { it.name in setOf("answer", "speak", "done") }) { "no TTS after a cancelled LLM: ${seen.map { it.name }}" }
        }
    }

    // LLM failure and an empty answer end at llm without speak.
    run {
        JobEngine(PriorityScheduler(QueuePolicy()), null).use { jobs ->
            for ((state, code) in listOf(VoiceAnswerState(true, false, error = "model failed") to "ANSWER_FAILED", VoiceAnswerState(true, true, "  ") to "EMPTY_ANSWER")) {
                val events = drain(VoiceTurn("t7", SpeechService(jobs, fakeHolder(FakeSpeech())).submit(client, utterance(1f)), Answers({ true }, { state })))
                check(events.last().name == "failed" && events.last().data["stage"] == "llm" && events.last().data["code"] == code && events.none { it.name == "speak" }) { "llm stop: $events" }
            }
            val refused = drain(VoiceTurn("t8", SpeechService(jobs, fakeHolder(FakeSpeech())).submit(client, utterance(1f))) { _, _ -> throw VoiceStageRefused("QUEUE_FULL", "The queue is full.") })
            check(refused.map { it.name }.takeLast(2) == listOf("transcript", "failed") && refused.last().data["code"] == "QUEUE_FULL" && refused.last().data["stage"] == "llm")
        }
    }

    // Master priority at each enqueue: the STT job of the master's turn passes a client's earlier turn, and the answer stage runs as the master.
    run {
        val stt = FakeSpeech()
        JobEngine(PriorityScheduler(QueuePolicy()), null).use { jobs ->
            val service = SpeechService(jobs, fakeHolder(stt))
            val blocker = Blocker(jobs, client)
            val order = CopyOnWriteArrayList<String>()
            val clientTurn = VoiceTurn("c", service.submit(client, utterance(1f))) { text, _ -> order += "client-llm"; object : VoiceAnswerRun { override val id = "c"; override fun cancel() {}; override fun poll() = VoiceAnswerState(true, true, "ok") } }
            val phoneTurn = VoiceTurn("m", service.submit(master, utterance(8f))) { text, _ -> order += "master-llm"; object : VoiceAnswerRun { override val id = "m"; override fun cancel() {}; override fun poll() = VoiceAnswerState(true, true, "ok") } }
            blocker.release()
            drain(phoneTurn); drain(clientTurn)
            check(stt.calls.toList() == listOf(8f, 1f)) { "master STT first: ${stt.calls}" }
            check(order.toList() == listOf("master-llm", "client-llm")) { "each LLM enqueue follows its own STT: $order" }
        }
    }

    // The SSE stream carries the events in order and ends after the terminal one; closing it early cancels the turn.
    run {
        val stt = FakeSpeech()
        JobEngine(PriorityScheduler(QueuePolicy()), null).use { jobs ->
            var ended = 0
            val text = VoiceTurnStream(VoiceTurn("s1", SpeechService(jobs, fakeHolder(stt)).submit(client, utterance(1f)), Answers({ true })), onEnd = { ended++ }).use { String(it.readAllBytes()) }
            val names = Regex("event: (\\w+)").findAll(text).map { it.groupValues[1] }.toList()
            check(names.collapsed() == listOf("start", "transcribing", "transcript", "answering", "answer", "speak", "done") && ended == 1) { "stream events $names ended=$ended" }
            check(text.contains("data: {\"id\":\"s1\"}")) { "events are SSE frames with JSON data" }

            val blocker = Blocker(jobs, other)
            val answers = Answers({ true })
            val turn = VoiceTurn("s2", SpeechService(jobs, fakeHolder(stt)).submit(client, utterance(2f)), answers)
            val abandoned = VoiceTurnStream(turn, idleMillis = 60, onEnd = { ended++ })
            Thread.sleep(400) // no reader ever comes back: the client is gone
            waitFor("abandoned stream cancels the turn") { turn.ended || ended == 2 }
            blocker.release()
            check(answers.started.get() == 0) { "an abandoned turn never starts the LLM stage" }
            abandoned.close()
        }
    }
    println("Voice turn checks passed: order, no LLM before/after STT failure, cancel at stt and llm, no speak after stop, master priority, SSE stream")
}
