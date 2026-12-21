package nodellm.gateway

import nodellm.core.TtsCatalog
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

/** The first call of a fake synthesis, as the engine saw it. */
internal data class TtsCall(val text: String, val voice: Int, val speed: Float, val language: String)

/**
 * A voice engine that records its calls and emits [chunks] chunks of [chunkSize] samples, each filled with the call's number so the order is
 * visible. [onChunk] lets a test hold or fail inside a call. [rate] is the output sample rate.
 */
internal class FakeTts(private val chunks: Int = 3, private val chunkSize: Int = 400, private val rate: Int = 44_100,
                       private val onChunk: (index: Int, self: FakeTts) -> Unit = { _, _ -> }) : TextToSpeech {
    val calls = CopyOnWriteArrayList<TtsCall>()
    val started = CountDownLatch(1)
    val concurrent = AtomicInteger(0)
    val maxConcurrent = AtomicInteger(0)
    @Volatile var cancelRequested = false
    @Volatile var closed = false
    override val loaded = TtsModelInfo("fake", 10, rate)
    override val threads: Int get() = 2

    override fun synthesize(text: String, voiceId: Int, speed: Float, language: String, sink: PcmSink): TtsResult {
        cancelRequested = false
        calls += TtsCall(text, voiceId, speed, language); started.countDown()
        maxConcurrent.accumulateAndGet(concurrent.incrementAndGet(), ::maxOf)
        try {
            var samples = 0L
            for (index in 0 until chunks) {
                onChunk(index, this)
                if (cancelRequested) throw TtsCancelled()
                if (!sink.accept(FloatArray(chunkSize) { (index + 1) / 10f }, rate)) throw TtsCancelled()
                samples += chunkSize
            }
            return TtsResult(rate, samples, 1, 2)
        } finally { concurrent.decrementAndGet() }
    }

    override fun cancel() { cancelRequested = true }
    override fun close() { closed = true }

    /** Waits inside a chunk until [cancel] arrives. */
    fun hold() { while (!cancelRequested) java.util.concurrent.locks.LockSupport.parkNanos(2_000_000) }
}

/** An installed package folder of the catalog entry with empty-but-sized files, so the store accepts it. */
internal fun installFakeVoice(folder: File): File {
    folder.mkdirs()
    TtsCatalog.SUPERTONIC_3_INT8.files.forEach { file -> java.io.RandomAccessFile(File(folder, file.name), "rw").use { it.setLength(file.bytes) } }
    return folder
}

internal fun fakeActiveVoice(voice: Int = 0, speed: Float = 1.0f, present: () -> Boolean = { true }) = object : ActiveTtsModel {
    override fun current() = if (present()) ActiveTtsModelRef("00000000-0000-0000-0000-000000000001", TtsCatalog.SUPERTONIC_3_INT8, "/voice", voice, speed) else null
}

internal fun fakeTtsHolder(engine: TextToSpeech, present: () -> Boolean = { true }, library: () -> String? = { null }) =
    TtsEngineHolder(library, fakeActiveVoice(present = present), { engine }, tasks = ManualTasks())

/** A scheduler the test fires by hand. */
internal class ManualTasks : DelayedTasks {
    private val pending = CopyOnWriteArrayList<Pair<Long, () -> Unit>>()
    var closed = false
    val delays: List<Long> get() = pending.map { it.first }
    override fun after(delayMillis: Long, task: () -> Unit): () -> Unit { val entry = delayMillis to task; pending += entry; return { pending.remove(entry) } }
    fun fire() { val due = pending.toList(); pending.clear(); due.forEach { it.second() } }
    override fun close() { closed = true }
}
