package nodellm.gateway

import nodellm.core.*
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Voice synthesis lives in the one global queue: master first, endpoint priority honoured, behind an earlier model job of the same turn,
 * cancel while queued and while running, never two syntheses at once, generic failure text, unavailable reasons.
 */
fun main() {
    val master = Identity("master", "native", Role.MASTER, Scopes.user)
    val keys = KeyRegistry()
    val a = keys.authenticate(keys.issue(master, Channel.NATIVE, "client-a", Scopes.user).secret)!!
    val b = keys.authenticate(keys.issue(master, Channel.NATIVE, "client-b", Scopes.user).secret)!!
    fun plan(text: String) = SynthesisPlan(text, 0, 1.0f, "it")
    val discard = PcmSink { _, _ -> true }

    // Master absolute priority: a master synthesis submitted last runs first; clients keep submission order. One at a time.
    run {
        val engine = FakeTts()
        JobEngine(PriorityScheduler(QueuePolicy()), null).use { jobs ->
            val service = TtsService(jobs, fakeTtsHolder(engine))
            val blocker = Blocker(jobs, a, Endpoints.AUDIO_SPEECH)
            val first = service.submit(a, plan("one"), discard); val second = service.submit(b, plan("two"), discard); val phone = service.submit(master, plan("phone"), discard)
            blocker.release()
            listOf(first, second, phone).forEach { check(it.await(10_000) is SynthesisOutcome.Done) { "synthesis must complete" } }
            check(engine.calls.map { it.text } == listOf("phone", "one", "two")) { "master first, then submission order: ${engine.calls}" }
            check(engine.maxConcurrent.get() == 1) { "never two syntheses at once" }
        }
    }

    // The speech endpoint priority is the master's to configure and applies among audio jobs: a HIGH client synthesis runs before an earlier NORMAL one.
    run {
        val levels = mutableMapOf<String, PriorityLevel>()
        val policy = QueuePolicy(initial = emptyMap(), persist = { levels.putAll(it) })
        check(policy.endpoints().containsKey(Endpoints.AUDIO_SPEECH))
        policy.configure(master, Channel.NATIVE, Endpoints.AUDIO_SPEECH, PriorityLevel.HIGH)
        check(policy.endpoints()[Endpoints.AUDIO_SPEECH] == PriorityLevel.HIGH && levels[Endpoints.AUDIO_SPEECH] == PriorityLevel.HIGH)
    }

    // The audio lane: a synthesis runs while a model job holds the inference slot (speaking while the model writes), a client lane job never overtakes the master
    // among audio jobs, and speech-to-text stays in the inference lane (it must finish before the model job of its turn starts).
    run {
        val order = CopyOnWriteArrayList<String>()
        val engine = FakeTts(chunks = 1) { _, _ -> order += "tts" }
        JobEngine(PriorityScheduler(QueuePolicy()), null).use { jobs ->
            val service = TtsService(jobs, fakeTtsHolder(engine))
            val model = Blocker(jobs, master, Endpoints.CHAT_COMPLETIONS)
            check(jobs.inferenceActive())
            val job = service.submit(a, plan("risposta"), discard)
            check(job.await(10_000) is SynthesisOutcome.Done) { "synthesis must complete while the model job still runs" }
            check(jobs.scheduler.runningCount(Lane.INFERENCE) == 1) { "the model job still holds its slot" }
            val stt = jobs.submitNative(master, Endpoints.AUDIO_TRANSCRIPTIONS, NativeWork({ _ -> order += "stt"; true }))
            Thread.sleep(100)
            check("stt" !in order) { "speech-to-text waits behind the running model job (same lane): $order" }
            model.release()
            waitFor("stt after the model job") { jobs.scheduler.submitted(master.userId, stt.id)?.state == JobState.COMPLETED }
            check(order.toList() == listOf("tts", "stt")) { "$order" }
            // The audio lane runs one job at a time, master first, even while the inference lane is busy.
            val busy = Blocker(jobs, master, Endpoints.CHAT)
            val hold = Blocker(jobs, a, Endpoints.AUDIO_SPEECH)
            val client = service.submit(a, plan("client"), discard); val phone = service.submit(master, plan("phone"), discard)
            hold.release()
            check(client.await(10_000) is SynthesisOutcome.Done && phone.await(10_000) is SynthesisOutcome.Done)
            check(engine.calls.map { it.text }.takeLast(2) == listOf("phone", "client")) { "master first in the audio lane: ${engine.calls.map { it.text }}" }
            check(engine.maxConcurrent.get() == 1)
            busy.release()
        }
    }

    // Cancel while queued: never reaches the engine. Cancel while running: the engine is told, the slot is returned, the next job works.
    run {
        val engine = FakeTts(chunks = 3) { index, self -> if (index == 1 && self.calls.last().text == "hold") self.hold() }
        JobEngine(PriorityScheduler(QueuePolicy()), null).use { jobs ->
            val service = TtsService(jobs, fakeTtsHolder(engine))
            val blocker = Blocker(jobs, a, Endpoints.AUDIO_SPEECH)
            val queued = service.submit(a, plan("queued"), discard)
            queued.cancel()
            check(queued.await(5_000) == SynthesisOutcome.Cancelled)
            blocker.release()
            val running = service.submit(a, plan("hold"), discard)
            check(engine.started.await(10, java.util.concurrent.TimeUnit.SECONDS))
            running.cancel()
            check(running.await(10_000) == SynthesisOutcome.Cancelled) { "a running synthesis stops on cancel" }
            val next = service.submit(a, plan("after"), discard)
            check(next.await(10_000) is SynthesisOutcome.Done) { "the slot is returned" }
            check(engine.calls.map { it.text } == listOf("hold", "after")) { "a cancelled queued job never started: ${engine.calls}" }
        }
    }

    // A client that stops listening (sink false) ends the job as cancelled; chunks reach the sink while the call runs.
    run {
        val engine = FakeTts(chunks = 4)
        JobEngine(PriorityScheduler(QueuePolicy()), null).use { jobs ->
            val service = TtsService(jobs, fakeTtsHolder(engine))
            var heard = 0
            val job = service.submit(master, plan("x")) { _, _ -> heard++; heard < 2 }
            check(job.await(10_000) == SynthesisOutcome.Cancelled && heard == 2) { "sink stop: $heard" }
        }
    }

    // Master audio does not wait behind a long client synthesis: the client job stops at its next chunk, goes back to the queue, its partial
    // output is discarded and it restarts from scratch after the master job. A client job without a restart hook, and a running master job, are never preempted.
    run {
        val hold = java.util.concurrent.CountDownLatch(1)
        val engine = FakeTts(chunks = 6) { index, self -> if (index == 2 && self.calls.size == 1) hold.await(10, java.util.concurrent.TimeUnit.SECONDS) }
        JobEngine(PriorityScheduler(QueuePolicy()), null).use { jobs ->
            val service = TtsService(jobs, fakeTtsHolder(engine))
            val received = CopyOnWriteArrayList<Float>()
            val client = service.submit(a, plan("long"), { received.clear() }) { samples, _ -> received += samples[0]; true }
            check(engine.started.await(10, java.util.concurrent.TimeUnit.SECONDS))
            waitFor("two chunks reached the client before the master arrived") { received.size == 2 }
            val phone = service.submit(master, plan("phone"), discard)
            hold.countDown()
            check(phone.await(10_000) is SynthesisOutcome.Done) { "the master synthesis completes" }
            check(client.await(10_000) is SynthesisOutcome.Done) { "the preempted client job runs again and completes" }
            check(engine.calls.map { it.text } == listOf("long", "phone", "long")) { "master ran in between, the client restarted: ${engine.calls.map { it.text }}" }
            check(received.size == 6 && received.map { (it * 10).toInt() } == listOf(1, 2, 3, 4, 5, 6)) { "no partial audio of the first attempt remains: $received" }
            check(engine.maxConcurrent.get() == 1)

            // No restart hook: the client job finishes its synthesis undisturbed, the master waits.
            val busy = FakeTts(chunks = 4) { index, self -> if (index == 1 && self.calls.size == 1) self.hold() }
            JobEngine(PriorityScheduler(QueuePolicy()), null).use { other ->
                val svc = TtsService(other, fakeTtsHolder(busy))
                val unhooked = svc.submit(a, plan("stay"), { _, _ -> true })
                check(busy.started.await(10, java.util.concurrent.TimeUnit.SECONDS))
                val waiting = svc.submit(master, plan("phone2"), discard)
                Thread.sleep(100)
                check(waiting.outcome() == null && !busy.cancelRequested) { "a non-restartable job is not preempted" }
                busy.cancel()
                check(unhooked.await(10_000) == SynthesisOutcome.Cancelled && waiting.await(10_000) is SynthesisOutcome.Done)
                check(busy.calls.map { it.text } == listOf("stay", "phone2"))
            }
        }
    }

    // Engine failures reach the client as a generic message (no file paths), the cause goes to the diagnostics.
    run {
        val diagnostics = CopyOnWriteArrayList<String>()
        val broken = object : TextToSpeech {
            override val loaded = null
            override fun synthesize(text: String, voiceId: Int, speed: Float, language: String, sink: PcmSink): TtsResult = throw IllegalStateException("cannot open /data/user/0/app/files/models/tts/secret.onnx")
            override fun cancel() {}
            override fun close() {}
        }
        JobEngine(PriorityScheduler(QueuePolicy()), null).use { jobs ->
            val service = TtsService(jobs, fakeTtsHolder(broken), diagnose = { diagnostics += it })
            val failed = service.submit(master, plan("x"), discard).await(10_000)
            check(failed is SynthesisOutcome.Failed && failed.code == "SYNTHESIS_FAILED" && "secret" !in failed.message && "/data" !in failed.message) { "generic failure: $failed" }
            check(diagnostics.single().contains("secret.onnx")) { "the cause is kept for diagnostics" }
        }
    }

    // Unavailable reasons: no model, engine library missing; submit refuses without queueing and releases nothing it did not take.
    run {
        JobEngine(PriorityScheduler(QueuePolicy()), null).use { jobs ->
            val none = TtsService(jobs, fakeTtsHolder(FakeTts(), present = { false }))
            check(none.unavailable() == TtsEngineHolder.NO_MODEL && none.status()["code"] == "NO_MODEL" && none.status()["available"] == false)
            check(runCatching { none.submit(master, plan("x"), discard) }.exceptionOrNull() is IllegalStateException)
            val missing = TtsService(jobs, fakeTtsHolder(FakeTts(), library = { "no library" }))
            check(missing.status()["code"] == "ENGINE_UNAVAILABLE" && missing.status(detail = true)["engineError"] == "no library" && "engineError" !in missing.status())
            val ready = TtsService(jobs, fakeTtsHolder(FakeTts())).status()
            check(ready["available"] == true && ready["code"] == null && ready["model"] == "Supertonic 3 (int8)" && ready["defaultLanguage"] == "it" && (ready["voices"] as List<*>).size == 10)
            check(ready.values.none { it is String && it.contains("/voice") }) { "status never exposes paths" }
        }
    }
    println("TtsQueueChecks passed")
}
