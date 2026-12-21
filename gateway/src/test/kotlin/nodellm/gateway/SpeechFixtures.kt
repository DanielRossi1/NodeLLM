package nodellm.gateway

import nodellm.core.*
import java.io.ByteArrayOutputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** A speech engine that records what it was asked and lets a test hold, fail or cancel a transcription. */
internal class FakeSpeech(private val behaviour: (FloatArray, FakeSpeech) -> Transcription = { _, _ -> Transcription("hello world", "en", 100, 5) }) : SpeechToText {
    /** First sample of each transcribed utterance, in the order the engine saw them. */
    val calls = CopyOnWriteArrayList<Float>()
    /** The language each call received (null for automatic detection), in order. */
    val languages = CopyOnWriteArrayList<String?>()
    val running = CountDownLatch(1)
    @Volatile var cancelRequested = false
    /** Simulates a cancel lost in the window before the engine's own ticket: the first cancel() is ignored. */
    @Volatile var dropFirstCancel = false
    override val loaded = SpeechModelInfo("fake", "/models/ggml-fake.bin", true)
    override fun transcribe(pcm: FloatArray, sampleRate: Int, language: String?, translate: Boolean): Transcription {
        calls += pcm[0]; languages += language; running.countDown()
        return behaviour(pcm, this)
    }
    override fun cancel() { if (dropFirstCancel) { dropFirstCancel = false; return }; cancelRequested = true }
    override fun close() {}
    /** Blocks until [cancel] arrives, then reports the cancellation like the native engine. */
    fun hold(): Nothing { while (!cancelRequested) java.util.concurrent.locks.LockSupport.parkNanos(2_000_000); throw SpeechCancelled() }
}

internal fun fakeHolder(fake: SpeechToText?, model: String? = "/models/ggml-fake.bin") =
    SpeechEngineHolder({ null }, { model }, { true }, { checkNotNull(fake) })

internal fun utterance(marker: Float) = DecodedAudio(FloatArray(1600) { marker }, 16_000)

/** A running native job that holds the worker until [release], so later submissions queue behind it. */
/** Holds the slot of [endpoint]'s lane until released (the audio lane for speech synthesis, otherwise the inference lane). */
internal class Blocker(jobs: JobEngine, identity: Identity, endpoint: String = Endpoints.CHAT) {
    private val started = CountDownLatch(1)
    private val release = CountDownLatch(1)
    val id = jobs.submitNative(identity, endpoint, NativeWork({ _ -> started.countDown(); release.await(30, TimeUnit.SECONDS); true })).id
    init { check(started.await(10, TimeUnit.SECONDS)) { "blocker did not start" } }
    fun release() = release.countDown()
}

internal fun waitFor(message: String, condition: () -> Boolean) {
    val deadline = System.nanoTime() + 10_000_000_000L
    while (!condition()) { check(System.nanoTime() < deadline) { "Timed out: $message" }; Thread.sleep(2) }
}

/** Little-endian WAV bytes: PCM16 by default, or 32-bit float / 24-bit PCM. */
internal fun wavBytes(samples: List<Float>, rate: Int = 16_000, channels: Int = 1, bits: Int = 16, float: Boolean = false, dataSize: Int? = null): ByteArray {
    val body = ByteArrayOutputStream()
    for (value in samples) {
        val clamped = value.coerceIn(-1f, 1f)
        when {
            float -> java.nio.ByteBuffer.allocate(4).order(java.nio.ByteOrder.LITTLE_ENDIAN).putFloat(clamped).array().forEach { body.write(it.toInt()) }
            bits == 24 -> { val v = (clamped * 8388607).toInt(); body.write(v and 255); body.write((v shr 8) and 255); body.write((v shr 16) and 255) }
            else -> { val v = (clamped * 32767).toInt(); body.write(v and 255); body.write((v shr 8) and 255) }
        }
    }
    val data = body.toByteArray()
    val out = ByteArrayOutputStream()
    fun int(v: Int) { for (i in 0..3) out.write((v shr (8 * i)) and 255) }
    fun short(v: Int) { out.write(v and 255); out.write((v shr 8) and 255) }
    val width = if (float) 32 else bits
    out.write("RIFF".toByteArray()); int(36 + data.size); out.write("WAVE".toByteArray())
    out.write("fmt ".toByteArray()); int(16); short(if (float) 3 else 1); short(channels); int(rate); int(rate * channels * width / 8); short(channels * width / 8); short(width)
    out.write("data".toByteArray()); int(dataSize ?: data.size); out.write(data)
    return out.toByteArray()
}

/** multipart/form-data body with the given parts: name to (filename or null, content bytes). */
internal fun multipart(boundary: String, vararg parts: Triple<String, String?, ByteArray>): ByteArray {
    val out = ByteArrayOutputStream()
    for ((name, filename, content) in parts) {
        out.write("--$boundary\r\nContent-Disposition: form-data; name=\"$name\"${filename?.let { "; filename=\"$it\"" } ?: ""}\r\n".toByteArray())
        if (filename != null) out.write("Content-Type: audio/wav\r\n".toByteArray())
        out.write("\r\n".toByteArray()); out.write(content); out.write("\r\n".toByteArray())
    }
    out.write("--$boundary--\r\n".toByteArray())
    return out.toByteArray()
}

/** Event names with repeated `transcribing` collapsed: a queue state change (QUEUED, RUNNING) repeats it, and when it happens is timing. */
internal fun List<String>.collapsed(): List<String> = filterIndexed { i, name -> !(name == "transcribing" && i > 0 && this[i - 1] == "transcribing") }
