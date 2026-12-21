package nodellm.gateway

import java.io.ByteArrayOutputStream

/** The TextToSpeech port with a fake engine, the WAV encoder and the request plan of the service. */
fun main() {
    // Chunks arrive in order, the final result comes once, and the real-time factor is processing over audio time.
    run {
        val engine = FakeTts(chunks = 3, chunkSize = 441, rate = 44_100)
        val received = mutableListOf<Float>()
        val result = engine.synthesize("Ciao a tutti.", 1, 1.0f, "it") { samples, rate -> check(rate == 44_100); received += samples[0]; true }
        check(received == listOf(0.1f, 0.2f, 0.3f)) { "chunks in order: $received" }
        check(result.sampleCount == 1323L && result.audioMillis == 30L && result.processingMillis == 2L && result.firstAudioMillis == 1L) { "$result" }
        check(kotlin.math.abs(result.realTimeFactor - 2.0 / 30.0) < 1e-9)
        check(TtsResult(44_100, 0, 0, 5).realTimeFactor == 0.0) { "no audio means no factor" }
    }

    // A sink that returns false stops the call at once: no further chunk is produced.
    run {
        val engine = FakeTts(chunks = 5)
        var seen = 0
        val outcome = runCatching { engine.synthesize("x", 0, 1.0f, "it") { _, _ -> seen++; seen < 2 } }
        check(outcome.exceptionOrNull() is TtsCancelled && seen == 2) { "the sink stopped the synthesis after its second chunk: $seen" }
    }

    // cancel() from another thread ends a running call promptly.
    run {
        val engine = FakeTts(chunks = 3) { index, self -> if (index == 1) self.hold() }
        var failure: Throwable? = null
        val worker = Thread { failure = runCatching { engine.synthesize("x", 0, 1.0f, "it") { _, _ -> true } }.exceptionOrNull() }
        worker.start()
        check(engine.started.await(5, java.util.concurrent.TimeUnit.SECONDS))
        val begin = System.nanoTime()
        engine.cancel(); worker.join(5_000)
        check(!worker.isAlive && failure is TtsCancelled) { "cancel ended the call: $failure" }
        check((System.nanoTime() - begin) / 1_000_000 < 2_000) { "cancel returns promptly" }
    }

    // WAV container: 44-byte header, little-endian PCM16, clipping, NaN as silence.
    run {
        val pcm = ByteArrayOutputStream()
        WavEncoder.pcm16(floatArrayOf(0f, 1f, -1f, 2f, -3f, Float.NaN, 0.5f), pcm)
        val bytes = pcm.toByteArray()
        fun sample(i: Int) = ((bytes[2 * i + 1].toInt() shl 8) or (bytes[2 * i].toInt() and 255))
        check(bytes.size == 14 && sample(0) == 0 && sample(1) == 32767 && sample(2) == -32767 && sample(3) == 32767 && sample(4) == -32767 && sample(5) == 0 && sample(6) == 16384) { "pcm16 values" }
        val wav = WavEncoder.wav(24_000, bytes)
        check(wav.size == 44 + 14 && String(wav, 0, 4) == "RIFF" && String(wav, 8, 8) == "WAVEfmt " && String(wav, 36, 4) == "data")
        val decoded = WavDecoder.decode(wav)
        check(decoded.sampleRate == 24_000 && decoded.samples.size == 7 && kotlin.math.abs(decoded.samples[6] - 0.5f) < 1e-3f) { "the encoder's output decodes" }
        check(runCatching { WavEncoder.header(0, 10) }.isFailure && runCatching { WavEncoder.header(8_000, -1) }.isFailure)
    }

    // Request plan: defaults come from the master's selection; anything out of range is refused before queueing.
    run {
        JobEngine(nodellm.core.PriorityScheduler(nodellm.core.QueuePolicy()), null).use { jobs ->
            val service = TtsService(jobs, TtsEngineHolder({ null }, fakeActiveVoice(voice = 3, speed = 1.1f), { FakeTts() }, tasks = ManualTasks()))
            val plan = service.plan(SynthesisRequest("  Buongiorno.  "))
            check(plan == SynthesisPlan("Buongiorno.", 3, 1.1f, "it")) { "defaults: $plan" }
            check(service.plan(SynthesisRequest("hi", voice = 9, speed = 0.8f, language = "EN")) == SynthesisPlan("hi", 9, 0.8f, "en"))
            fun refused(request: SynthesisRequest) = runCatching { service.plan(request) }.exceptionOrNull() is IllegalArgumentException
            check(refused(SynthesisRequest("   ")) && refused(SynthesisRequest("x".repeat(TtsLimits.MAX_CHARS + 1))))
            check(refused(SynthesisRequest("x", voice = 10)) && refused(SynthesisRequest("x", voice = -1)))
            check(refused(SynthesisRequest("x", speed = 0.5f)) && refused(SynthesisRequest("x", speed = 1.4f)))
            check(refused(SynthesisRequest("x", language = "xx")) && refused(SynthesisRequest("x", language = "italian")))
            check(service.plan(SynthesisRequest("x".repeat(TtsLimits.MAX_CHARS))).text.length == TtsLimits.MAX_CHARS)
        }
    }
    println("TextToSpeechPortChecks passed")
}
