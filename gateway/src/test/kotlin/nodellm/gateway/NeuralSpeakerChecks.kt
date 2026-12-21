package nodellm.gateway

import nodellm.core.*
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private class FakePlayer : PcmPlayer {
    val events = CopyOnWriteArrayList<String>()
    @Volatile var stopped = false
    override fun write(samples: FloatArray, sampleRate: Int): Boolean { if (stopped) return false; events += "write:${samples[0]}"; return true }
    override fun finish() { events += "finish" }
    override fun stop() { stopped = true; events += "stop" }
    override fun close() { events += "close" }
}

private class Done { val latch = CountDownLatch(1); @Volatile var problem: String? = "unset"; val count = java.util.concurrent.atomic.AtomicInteger()
    val callback: (String?) -> Unit = { problem = it; count.incrementAndGet(); latch.countDown() } }

/** Hands-free voice with the app's own model: sentence groups, queue use, barge-in, failures, and the speaker choice. */
fun main() {
    val master = Identity("master", "native", Role.MASTER, Scopes.user)
    val client = Identity("client", "native", Role.USER, Scopes.user)

    // Chunking: whole sentences only; very short ones merge; only an overlong one is cut, at a clause end; the first sentence is cut sooner.
    check(SpeechChunks.plan(emptyList()).isEmpty())
    check(SpeechChunks.plan(listOf("Uno.", "Due.", "Tre.")) == listOf("Uno. Due. Tre."))
    val sentence = "Questa è una frase di media lunghezza che resta intera fino al punto."
    check(SpeechChunks.plan(listOf(sentence, sentence, sentence)) == listOf(sentence, sentence, sentence)) { "sentences are never cut mid-phrase or glued together" }
    val ciao = SpeechChunks.plan(listOf("Ciao!", "Una frase di prova in italiano con il numero quarantadue e l'orario quattordici e trenta."))
    check(ciao.size == 1 && ciao.first().startsWith("Ciao! Una frase")) { "a very short sentence is spoken with its neighbour: $ciao" }
    val long = "Questa è una frase molto lunga, con diverse parti separate da virgole, che continua ancora per un po' di tempo, finché non arriva alla fine del discorso; poi ancora altre parole, e infine il punto."
    val cut = SpeechChunks.plan(listOf(long))
    check(cut.size >= 2 && cut.all { it.length <= SpeechChunks.LONG_CHARS } && cut.joinToString(" ") == long) { "a long sentence is cut only at clause ends: $cut" }
    check(cut.dropLast(1).all { it.last() in ",;:" }) { "every cut is after a comma, semicolon or colon: $cut" }
    val firstLong = "Una frase iniziale lunga che contiene molte parole ma una virgola dopo circa sessanta caratteri, poi continua ancora a lungo con altre parole fino a superare i centocinquanta caratteri totali."
    val opening = SpeechChunks.plan(listOf(firstLong))
    check(opening.size == 2 && opening.first().endsWith(",") && opening.first().length in SpeechChunks.FIRST_SPLIT_FROM..SpeechChunks.FIRST_LONG_CHARS) { "a long first sentence is cut at the first comma after about 60 chars: $opening" }
    check(SpeechChunks.plan(listOf(firstLong), first = false).size == 1) { "later sentences use the longer limit" }
    val unbroken = "x ".repeat(400)
    check(SpeechChunks.plan(listOf(unbroken)).all { it.length <= SpeechChunks.HARD_CHARS }) { "a text without punctuation is still cut, at spaces" }

    // BufferedPlayer: look-ahead is bounded, order is kept, finish waits for everything, stop drops queued audio and unblocks writers.
    run {
        val gate = CountDownLatch(1)
        val written = CopyOnWriteArrayList<Float>()
        val inner = object : PcmPlayer {
            @Volatile var stopped = false; @Volatile var finished = false
            override fun write(samples: FloatArray, sampleRate: Int): Boolean { gate.await(5, TimeUnit.SECONDS); if (stopped) return false; written += samples[0]; return true }
            override fun finish() { finished = true }
            override fun stop() { stopped = true; gate.countDown() }
            override fun close() {}
        }
        val player = BufferedPlayer(inner, aheadBlocks = 1)
        val rate = 1000 // 1000 samples = 1 s
        val accepted = java.util.concurrent.atomic.AtomicInteger()
        val writer = Thread { for (i in 1..6) { if (!player.write(FloatArray(rate) { i.toFloat() }, rate)) break; accepted.incrementAndGet() } }.apply { start() }
        Thread.sleep(200)
        // One block is held by the device and one waits in the queue: the writer is blocked on the third, not unbounded.
        check(accepted.get() == 2) { "look-ahead bounded: ${accepted.get()}" }
        player.stop(); writer.join(2000)
        check(!writer.isAlive && !player.write(FloatArray(rate), rate)) { "stop unblocks the writer and refuses more" }
        player.close()
        val ordered = BufferedPlayer(object : PcmPlayer {
            override fun write(samples: FloatArray, sampleRate: Int): Boolean { Thread.sleep(5); written += samples[0] * 10; return true }
            override fun finish() { written += -1f }
            override fun stop() {}
            override fun close() {}
        })
        written.clear()
        for (i in 1..4) check(ordered.write(FloatArray(10) { i.toFloat() }, 1000))
        ordered.finish(); ordered.close()
        check(written.toList() == listOf(10f, 20f, 30f, 40f, -1f)) { "in order, finish after the last write: $written" }
    }

    // A device that throws on write (AudioTrack could not open): the drain thread survives to report, writers are released, finish returns, the failure is actionable.
    run {
        val broken = BufferedPlayer(object : PcmPlayer {
            override fun write(samples: FloatArray, sampleRate: Int): Boolean = throw IllegalStateException("AudioTrack init failed")
            override fun finish() {}
            override fun stop() {}
            override fun close() {}
        })
        val writer = Thread { for (i in 1..5) if (!broken.write(FloatArray(10), 1000)) break }.apply { start() }
        writer.join(3000)
        check(!writer.isAlive) { "writer released after the device threw" }
        val finisher = Thread { broken.finish() }.apply { start() }
        finisher.join(3000)
        check(!finisher.isAlive && broken.failure == BufferedPlayer.DEVICE_PROBLEM) { "finish returns and reports: ${broken.failure}" }
        check(!broken.write(FloatArray(10), 1000)) { "no more writes accepted" }
        broken.close()
        // The speaker surfaces it as done(problem) instead of waiting forever.
        val engine = FakeTts(chunks = 4, chunkSize = 10)
        JobEngine(PriorityScheduler(QueuePolicy()), null).use { jobs ->
            val done = Done()
            val speaker = NeuralSpeaker(TtsService(jobs, fakeTtsHolder(engine)), master, { object : PcmPlayer {
                override fun write(samples: FloatArray, sampleRate: Int): Boolean = throw IllegalStateException("no audio")
                override fun finish() {}
                override fun stop() {}
                override fun close() {}
            } })
            check(speaker.speak("Uno due tre. Quattro cinque sei. Sette otto nove. Dieci undici dodici.", "it", done.callback))
            check(done.latch.await(10, TimeUnit.SECONDS)) { "done is reported after a device failure" }
            check(done.problem == BufferedPlayer.DEVICE_PROBLEM) { "actionable problem: ${done.problem}" }
        }
    }

    // Look-ahead through the speaker: the next chunk is synthesised while the player is still busy with the previous one, never more than the bound.
    run {
        val engine = FakeTts(chunks = 1, chunkSize = 220_500) // 5 s of audio per chunk
        val release = CountDownLatch(1)
        val slow = object : PcmPlayer {
            val chunks = java.util.concurrent.atomic.AtomicInteger()
            override fun write(samples: FloatArray, sampleRate: Int): Boolean { chunks.incrementAndGet(); release.await(10, TimeUnit.SECONDS); return true }
            override fun finish() {}
            override fun stop() { release.countDown() }
            override fun close() {}
        }
        JobEngine(PriorityScheduler(QueuePolicy()), null).use { jobs ->
            val done = Done()
            val text = (1..8).joinToString(" ") { "Questa è la frase numero $it del discorso di prova." }
            val planned = SpeechChunks.plan(SpokenText.sentences(text, "it")).size
            check(planned >= 4) { "fixture needs several chunks: $planned" }
            val speaker = NeuralSpeaker(TtsService(jobs, fakeTtsHolder(engine)), master, { slow })
            speaker.speak(text, "it", done.callback)
            waitFor("chunks synthesised while the first is still playing") { engine.calls.size >= 3 }
            Thread.sleep(150)
            check(engine.calls.size == 3 && engine.calls.size < planned) { "bounded look-ahead (one playing, one queued, one synthesised and waiting): ${engine.calls.size} of $planned" }
            check(slow.chunks.get() == 1) { "the device holds the first chunk: ${slow.chunks.get()}" }
            speaker.stop()
            check(!done.latch.await(300, TimeUnit.MILLISECONDS)) { "no done after stop" }
            check(engine.calls.size < planned) { "cancel stops further chunks" }
        }
    }

    // A full answer: one chunk synthesised as queue jobs of the master, audio in order, finish, close, done(null) once.
    run {
        val engine = FakeTts(chunks = 2, chunkSize = 10)
        JobEngine(PriorityScheduler(QueuePolicy()), null).use { jobs ->
            val player = FakePlayer(); val done = Done()
            val service = TtsService(jobs, fakeTtsHolder(engine))
            val speaker = NeuralSpeaker(service, master, { player })
            check(speaker.unavailableReason == null)
            val blocker = Blocker(jobs, client, Endpoints.AUDIO_SPEECH)
            check(speaker.speak("Buongiorno. Come stai oggi? Io sto bene. Grazie.", "it-IT", done.callback))
            Thread.sleep(50)
            check(engine.calls.isEmpty()) { "the synthesis waits in the global queue behind the running job" }
            blocker.release()
            check(done.latch.await(10, TimeUnit.SECONDS) && done.problem == null && done.count.get() == 1) { "done once, no problem: ${done.problem}" }
            check(engine.calls.map { it.text } == listOf("Buongiorno. Come stai oggi?", "Io sto bene. Grazie.") && engine.calls.all { it.language == "it" })
            // The speaker plays through a loudness stage (GainPlayer), so sample values are scaled: the order and kinds of calls are what is checked.
            check(player.events.map { it.substringBefore(':') } == listOf("write", "write", "write", "write", "finish", "close")) { "${player.events}" }
            speaker.close()
        }
    }

    // Streaming (18 Dec 2026): sentences are queued as the model writes them. The first one is synthesised and played before the later ones exist (while an
    // inference job still runs: the synthesis uses the audio lane), the order is kept, done comes once after finish() and the last sentence, and the whole
    // thing is one stream per answer.
    run {
        val engine = FakeTts(chunks = 1)
        JobEngine(PriorityScheduler(QueuePolicy()), null).use { jobs ->
            val player = FakePlayer(); val done = Done()
            val model = Blocker(jobs, master, Endpoints.CHAT_COMPLETIONS) // the model is still writing: it holds the inference slot
            val speaker = NeuralSpeaker(TtsService(jobs, fakeTtsHolder(engine)), master, { player })
            val stream = speaker.stream("it", done.callback)!!
            stream.add("Questa è la prima frase della risposta.")
            waitFor("the first sentence is synthesised and played while the model still runs") { engine.calls.size == 1 && player.events.any { it.startsWith("write") } }
            check(jobs.inferenceActive() && done.count.get() == 0)
            stream.add("Questa è la seconda frase della risposta.")
            waitFor("second sentence synthesised") { engine.calls.size == 2 }
            check(done.count.get() == 0) { "not done before finish()" }
            stream.add("Terza frase, un po' più lunga delle altre due.")
            stream.finish()
            check(done.latch.await(10, TimeUnit.SECONDS) && done.problem == null && done.count.get() == 1)
            check(engine.calls.map { it.text } == listOf("Questa è la prima frase della risposta.", "Questa è la seconda frase della risposta.", "Terza frase, un po' più lunga delle altre due.")) { "${engine.calls.map { it.text }}" }
            check(player.events.last() == "close" && player.events.count { it == "finish" } == 1)
            model.release(); speaker.close()
        }
        // Stop in the middle of an answer: queued sentences are dropped, the running synthesis is cancelled, the player stopped, done never reported.
        val slow = FakeTts(chunks = 3) { index, self -> if (index == 1) self.hold() }
        JobEngine(PriorityScheduler(QueuePolicy()), null).use { jobs ->
            val player = FakePlayer(); val done = Done()
            val speaker = NeuralSpeaker(TtsService(jobs, fakeTtsHolder(slow)), master, { player })
            val stream = speaker.stream(null, done.callback)!!
            stream.add("Frase in sintesi quando arriva lo stop."); stream.add("Frase in coda che non deve partire mai."); stream.add("Un'altra frase in coda dopo la seconda.")
            check(slow.started.await(10, TimeUnit.SECONDS))
            speaker.stop()
            Thread.sleep(150)
            check(slow.calls.size == 1 && player.stopped && done.count.get() == 0) { "queued sentences never start after stop: ${slow.calls.map { it.text }}" }
            stream.add("Frase aggiunta dopo lo stop, mai letta.")
            Thread.sleep(50)
            check(slow.calls.size == 1)
            speaker.close()
        }
    }

    // A language the voice does not speak uses the package default instead of failing or skipping.
    run {
        val engine = FakeTts(chunks = 1)
        JobEngine(PriorityScheduler(QueuePolicy()), null).use { jobs ->
            val done = Done()
            NeuralSpeaker(TtsService(jobs, fakeTtsHolder(engine)), master, { FakePlayer() }).speak("Ciao.", "xx-XX", done.callback)
            check(done.latch.await(10, TimeUnit.SECONDS) && done.problem == null && engine.calls.single().language == "it")
        }
    }

    // Barge-in: stop cancels the running job, flushes the player and never calls done.
    run {
        val engine = FakeTts(chunks = 3) { index, self -> if (index == 1) self.hold() }
        JobEngine(PriorityScheduler(QueuePolicy()), null).use { jobs ->
            val player = FakePlayer(); val done = Done()
            val speaker = NeuralSpeaker(TtsService(jobs, fakeTtsHolder(engine)), master, { player })
            speaker.speak("Una frase molto lunga.", null, done.callback)
            check(engine.started.await(10, TimeUnit.SECONDS))
            Thread.sleep(50)
            speaker.stop()
            waitFor("player closed") { "close" in player.events }
            check("stop" in player.events && "finish" !in player.events) { "${player.events}" }
            check(!done.latch.await(300, TimeUnit.MILLISECONDS) && done.count.get() == 0) { "done is not called after stop" }
            // The slot is free again for the next answer.
            val next = Done()
            val second = NeuralSpeaker(TtsService(jobs, fakeTtsHolder(FakeTts(chunks = 1))), master, { FakePlayer() })
            second.speak("Ancora.", null, next.callback)
            check(next.latch.await(10, TimeUnit.SECONDS) && next.problem == null)
        }
    }

    // Failure: the generic message reaches done once; nothing leaks paths.
    run {
        val broken = object : TextToSpeech {
            override val loaded = null
            override fun synthesize(text: String, voiceId: Int, speed: Float, language: String, sink: PcmSink): TtsResult = throw IllegalStateException("/data/secret.onnx")
            override fun cancel() {}
            override fun close() {}
        }
        JobEngine(PriorityScheduler(QueuePolicy()), null).use { jobs ->
            val player = FakePlayer(); val done = Done()
            NeuralSpeaker(TtsService(jobs, fakeTtsHolder(broken)), master, { player }).speak("Una. Due.", null, done.callback)
            check(done.latch.await(10, TimeUnit.SECONDS) && done.count.get() == 1)
            check(done.problem!!.startsWith("Speech synthesis failed") && "secret" !in done.problem!! && "finish" !in player.events && "close" in player.events) { "${done.problem} ${player.events}" }
        }
    }

    // No voice: speak is refused and the reason is the owner's message; while the library is still being read nothing is claimed.
    run {
        JobEngine(PriorityScheduler(QueuePolicy()), null).use { jobs ->
            val none = NeuralSpeaker(TtsService(jobs, fakeTtsHolder(FakeTts(), present = { false })), master, { FakePlayer() })
            check(!none.speak("x", null) {} && none.unavailableReason == Speaker.NO_VOICE)
            val booting = NeuralSpeaker(TtsService(jobs, TtsEngineHolder({ null }, fakeActiveVoice(present = { false }), { FakeTts() }, tasks = ManualTasks(), starting = { true })), master, { FakePlayer() })
            check(booting.unavailableReason == null)
        }
    }

    // Choice: the app's voice when ready, otherwise the platform engine; the page is told "no voice" only when neither can speak.
    run {
        class Probe(val reason: String?) : Speaker {
            val spoken = mutableListOf<String>(); var stops = 0
            override fun speak(text: String, language: String?, done: (String?) -> Unit): Boolean { spoken += text; return true }
            override fun stop() { stops++ }
            override val unavailableReason: String? get() = reason
        }
        var ready = true
        val primary = Probe(null); val fallback = Probe(Speaker.NO_VOICE)
        val choice = ChoiceSpeaker(primary, { ready }, fallback)
        check(choice.unavailableReason == null)
        choice.speak("a", null) {}; check(primary.spoken == listOf("a") && fallback.spoken.isEmpty())
        ready = false
        val absentPrimary = Probe(Speaker.NO_VOICE)
        val none = ChoiceSpeaker(absentPrimary, { ready }, fallback)
        check(none.unavailableReason == Speaker.NO_VOICE)
        val working = ChoiceSpeaker(absentPrimary, { ready }, Probe(null))
        check(working.unavailableReason == null); working.speak("b", null) {}
        check(choice.unavailableReason == null) { "a starting primary claims nothing" }
        choice.speak("c", null) {}; check(fallback.spoken == listOf("c"))
        choice.stop(); check(primary.stops == 1 && fallback.stops == 1)
    }
    println("NeuralSpeakerChecks passed")
}
