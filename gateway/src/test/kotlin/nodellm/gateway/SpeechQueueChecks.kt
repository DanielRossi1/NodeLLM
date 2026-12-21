package nodellm.gateway

import nodellm.core.*
import java.util.concurrent.TimeUnit

/**
 * Speech jobs live in the one global queue: master first, endpoint and key priority honoured, image jobs in the same
 * queue, cancel while queued and while running, generic failure text, unavailable reasons.
 */
fun main() {
    val master = Identity("master", "native", Role.MASTER, Scopes.user)
    val keys = KeyRegistry()
    val a = keys.authenticate(keys.issue(master, Channel.NATIVE, "client-a", Scopes.user).secret)!!
    val b = keys.authenticate(keys.issue(master, Channel.NATIVE, "client-b", Scopes.user).secret)!!
    check(Endpoints.AUDIO_TRANSCRIPTIONS in Endpoints.known && Endpoints.AUDIO_SPEECH in Endpoints.known && Endpoints.IMAGES in Endpoints.known)

    // Master absolute priority: a master transcription submitted last runs first; clients keep submission order.
    run {
        val fake = FakeSpeech()
        JobEngine(PriorityScheduler(QueuePolicy()), null).use { jobs ->
            val service = SpeechService(jobs, fakeHolder(fake))
            val blocker = Blocker(jobs, a)
            val first = service.submit(a, utterance(1f)); val second = service.submit(b, utterance(2f)); val phone = service.submit(master, utterance(9f))
            blocker.release()
            listOf(first, second, phone).forEach { check(it.await(10_000) is SpeechOutcome.Done) { "transcription must complete" } }
            check(fake.calls.toList() == listOf(9f, 1f, 2f)) { "master first, then submission order: ${fake.calls}" }
        }
    }

    // The master configures the speech endpoint like any endpoint, and the scheduler applies it to speech jobs.
    run {
        val levels = mutableMapOf<String, PriorityLevel>()
        val policy = QueuePolicy(initial = emptyMap(), persist = { levels.putAll(it) })
        check(policy.endpoints()[Endpoints.AUDIO_TRANSCRIPTIONS] == PriorityLevel.NORMAL && policy.endpoints().containsKey(Endpoints.AUDIO_SPEECH))
        policy.configure(master, Channel.NATIVE, Endpoints.AUDIO_TRANSCRIPTIONS, PriorityLevel.HIGH)
        check(levels[Endpoints.AUDIO_TRANSCRIPTIONS] == PriorityLevel.HIGH)
        // The speech job (HIGH endpoint) started before the earlier chat job.
        val started = java.util.concurrent.CopyOnWriteArrayList<String>()
        val probe = FakeSpeech { _, _ -> started += "speech"; Transcription("x", "en", 1, 1) }
        JobEngine(PriorityScheduler(policy), null).use { jobs ->
            val service = SpeechService(jobs, fakeHolder(probe))
            val blocker = Blocker(jobs, a)
            val chat = jobs.submitNative(b, Endpoints.CHAT, NativeWork({ _ -> started += "chat"; true }))
            val speech = service.submit(a, utterance(3f))
            blocker.release()
            check(speech.await(10_000) is SpeechOutcome.Done)
            waitFor("chat finished") { jobs.scheduler.submitted(b.userId, chat.id)?.state == JobState.COMPLETED }
            check(started.toList() == listOf("speech", "chat")) { "HIGH speech endpoint runs before an earlier NORMAL chat job: $started" }
        }
    }

    // Image jobs and speech jobs share the queue: the master's speech job passes a client's earlier image job.
    run {
        val fake = FakeSpeech()
        val rendered = java.util.concurrent.CopyOnWriteArrayList<String>()
        val backend = object : ImageBackend {
            override val loaded = ImageModelInfo("sd", "SD", "sd1")
            override fun generate(request: ImageGenerationRequest, cancelled: () -> Boolean, onProgress: (Int, Int) -> Unit): ByteArray { rendered += "image:${fake.calls.size}"; throw IllegalStateException("fixture") }
            override fun cancel() {}
        }
        val folder = java.nio.file.Files.createTempDirectory("speech-image").toFile()
        try {
            JobEngine(PriorityScheduler(QueuePolicy()), null).use { jobs ->
                val images = ImageEngine(backend, Attachments(AttachmentStore(folder)), jobs)
                val service = SpeechService(jobs, fakeHolder(fake))
                val blocker = Blocker(jobs, a)
                val image = images.submit(a, ImageGenerationRequest(prompt = "cat", width = 64, height = 64, steps = 1))
                val phone = service.submit(master, utterance(7f))
                blocker.release()
                check(phone.await(10_000) is SpeechOutcome.Done)
                waitFor("image ran") { rendered.isNotEmpty() }
                check(rendered.single() == "image:1") { "the image job ran after the master's transcription: $rendered" }
                check(jobs.scheduler.list(a).any { it.id == image.id && it.endpoint == Endpoints.IMAGES })
            }
        } finally { folder.deleteRecursively() }
    }

    // Cancel while queued: never reaches the engine. Cancel while running: the engine is told, the slot is returned, the next job works.
    run {
        val fake = FakeSpeech { pcm, self -> if (pcm[0] == 5f) self.hold() else Transcription("ok", "en", 1, 1) }
        JobEngine(PriorityScheduler(QueuePolicy()), null).use { jobs ->
            val service = SpeechService(jobs, fakeHolder(fake))
            val blocker = Blocker(jobs, a)
            val queued = service.submit(a, utterance(4f))
            queued.cancel()
            check(queued.await(2_000) == SpeechOutcome.Cancelled)
            blocker.release()
            val running = service.submit(a, utterance(5f))
            check(fake.running.await(10, TimeUnit.SECONDS))
            running.cancel()
            check(running.await(10_000) == SpeechOutcome.Cancelled) { "running cancel ends the job" }
            check(fake.calls.toList() == listOf(5f)) { "the queued job never reached the engine: ${fake.calls}" }
            val after = service.submit(b, utterance(6f))
            check(after.await(10_000) is SpeechOutcome.Done) { "the worker serves the next job after a cancel" }
            check(jobs.scheduler.submitted(a.userId, running.id)?.state == JobState.CANCELLED)
        }
    }

    // A cancel the engine missed (lost before its own ticket) is repeated while the call runs, so the job still ends.
    run {
        val fake = FakeSpeech { _, self -> self.hold() }.also { it.dropFirstCancel = true }
        JobEngine(PriorityScheduler(QueuePolicy()), null).use { jobs ->
            val service = SpeechService(jobs, fakeHolder(fake))
            val job = service.submit(a, utterance(7f))
            check(fake.running.await(10, TimeUnit.SECONDS))
            job.cancel()
            check(job.await(10_000) == SpeechOutcome.Cancelled) { "a lost first cancel does not leave the call running" }
        }
    }

    // Failures give clients a generic reason (no device paths); unavailable states name what is missing.
    run {
        val broken = FakeSpeech { _, _ -> throw IllegalStateException("cannot open /data/user/0/secret/ggml.bin") }
        JobEngine(PriorityScheduler(QueuePolicy()), null).use { jobs ->
            val outcome = SpeechService(jobs, fakeHolder(broken)).submit(a, utterance(1f)).await(10_000)
            check(outcome is SpeechOutcome.Failed && "/data" !in outcome.message && outcome.code == "TRANSCRIPTION_FAILED") { "generic failure: $outcome" }
            check(SpeechService(jobs, fakeHolder(null, model = null)).unavailable() == SpeechEngineHolder.NO_MODEL)
            check(SpeechService(jobs, SpeechEngineHolder({ "dlopen failed: /system/lib" }, { "/m/x.bin" }, { true }, { error("unused") })).unavailable() == SpeechEngineHolder.ENGINE_UNAVAILABLE)
            check(runCatching { SpeechService(jobs, fakeHolder(null, model = null)).submit(a, utterance(1f)) }.exceptionOrNull() is IllegalStateException)
            val status = SpeechService(jobs, SpeechEngineHolder({ "dlopen failed: /system/lib" }, { "/m/ggml-tiny.bin" }, { true }, { error("unused") }))
            check(status.status()["code"] == "ENGINE_UNAVAILABLE") { "a library failure has the stable code" }
            check(SpeechService(jobs, fakeHolder(null, model = null)).status()["code"] == "NO_MODEL") { "no model has the stable code" }
            var warm = false
            val cold = SpeechService(jobs, SpeechEngineHolder({ null }, { null }, { true }, { error("unused") }, starting = { !warm }))
            check(cold.status()["code"] == "STARTING" && cold.status()["available"] == false && cold.unavailable() == SpeechEngineHolder.STARTING) { "before the library is read: STARTING, not NO_MODEL" }
            warm = true
            check(cold.status()["code"] == "NO_MODEL") { "after it, no model is NO_MODEL" }
            check("code" in SpeechService(jobs, fakeHolder(FakeSpeech())).status() && SpeechService(jobs, fakeHolder(FakeSpeech())).status()["code"] == null) { "no code when available" }
            check("engineError" !in status.status() && status.status(detail = true)["engineError"] == "dlopen failed: /system/lib" && status.status()["model"] == "tiny")
        }
    }

    // Closing the engine releases waiters of queued speech jobs.
    run {
        val fake = FakeSpeech { _, self -> self.hold() }
        val jobs = JobEngine(PriorityScheduler(QueuePolicy()), null)
        val service = SpeechService(jobs, fakeHolder(fake))
        val running = service.submit(a, utterance(1f)); check(fake.running.await(10, TimeUnit.SECONDS))
        val queued = service.submit(a, utterance(2f))
        jobs.close()
        check(running.await(5_000) == SpeechOutcome.Cancelled && queued.await(5_000) == SpeechOutcome.Cancelled) { "close ends running and queued speech jobs" }
    }
    // Every finished job leaves one diagnostic line: queue wait, audio, engine time, real-time factor, threads and the language asked for and detected.
    run {
        val lines = java.util.concurrent.CopyOnWriteArrayList<String>()
        val fake = FakeSpeech { _, _ -> Transcription("ciao", "it", 2000, 500) }
        JobEngine(PriorityScheduler(QueuePolicy()), null).use { jobs ->
            val service = SpeechService(jobs, fakeHolder(fake), trace = { lines += it })
            check(service.submit(master, DecodedAudio(FloatArray(32_000), 16_000), "it").await(10_000) is SpeechOutcome.Done)
            check(service.submit(master, DecodedAudio(FloatArray(16_000), 16_000), null).await(10_000) is SpeechOutcome.Done)
        }
        check(lines.size == 2 && lines[0].contains("language=it detected=it") && lines[0].contains("audioS=2.00") && lines[0].contains("whisperMs=500") && lines[0].contains("rtf=0.25") &&
            lines[0].contains("queueWaitMs=") && lines[0].contains("threads=") && lines[1].contains("language=auto")) { "trace lines: $lines" }
    }

    println("Speech queue checks passed: master first, endpoint priority, shared with images, cancel queued/running, generic failures, close")
}
