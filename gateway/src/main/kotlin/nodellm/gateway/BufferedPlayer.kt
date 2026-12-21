package nodellm.gateway

import java.util.ArrayDeque
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Decouples synthesis from the device: [write] only queues the samples (it blocks while [aheadBlocks] blocks wait that the device thread has not taken yet, which is
 * the look-ahead bound: one block plays, [aheadBlocks] are ready), and one thread hands them to [inner] in order. Synthesis of the next chunk therefore runs
 * while the previous one still plays, and a finished chunk is ready before the one before it ends, instead of starting when its audio has nearly finished. [finish] waits until everything queued was played; [stop] drops it at once.
 */
class BufferedPlayer(private val inner: PcmPlayer, private val aheadBlocks: Int = DEFAULT_AHEAD_BLOCKS) : PcmPlayer {
    private class Block(val samples: FloatArray, val rate: Int)

    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private val queue = ArrayDeque<Block>()
    private var playing = false
    private var stopped = false
    private var thread: Thread? = null
    private var queuedMillis = 0L
    private var failed: String? = null

    /** Why playback ended abnormally (the device could not play), null otherwise; what the speaker reports instead of a silent stop. */
    override val failure: String? get() = lock.withLock { failed }

    override fun write(samples: FloatArray, sampleRate: Int): Boolean = lock.withLock {
        while (!stopped && queue.size >= aheadBlocks) changed.awaitUninterruptibly()
        if (stopped) return false
        if (thread == null) thread = Thread(::drain, "nodellm-voice-play").apply { isDaemon = true; start() }
        queue.add(Block(samples, sampleRate))
        queuedMillis += blockMillis(samples, sampleRate)
        changed.signalAll()
        true
    }

    private fun drain() {
        while (true) {
            val block = lock.withLock {
                while (!stopped && queue.isEmpty()) changed.awaitUninterruptibly()
                if (stopped) return
                playing = true
                queue.poll().also { changed.signalAll() }
            }
            var accepted = false
            var error: String? = null
            try { accepted = inner.write(block.samples, block.rate) } catch (cause: Throwable) { error = DEVICE_PROBLEM }
            lock.withLock {
                playing = false
                queuedMillis = maxOf(0L, queuedMillis - blockMillis(block.samples, block.rate))
                if (!accepted) { stopped = true; if (error != null && failed == null) failed = error }
                changed.signalAll()
            }
            if (error != null) return
        }
    }

    /** Waits for the queued audio, but never longer than its own duration plus [FINISH_SLACK_MILLIS]: a device that stopped consuming must not hold the caller forever. */
    override fun finish() {
        lock.withLock {
            val deadline = System.nanoTime() + (queuedMillis + FINISH_SLACK_MILLIS) * 1_000_000L
            while (!stopped && (queue.isNotEmpty() || playing)) {
                val left = deadline - System.nanoTime()
                if (left <= 0L) { if (failed == null) failed = DEVICE_PROBLEM; stopped = true; queue.clear(); changed.signalAll(); break }
                changed.awaitNanos(left)
            }
        }
        if (failure == null) inner.finish()
    }

    override fun stop() {
        lock.withLock { stopped = true; queue.clear(); changed.signalAll() }
        inner.stop()
    }

    /** Ends the thread and releases [inner] (which also unblocks a write the device still holds); does not flush what [inner] already plays. */
    override fun close() {
        lock.withLock { stopped = true; queue.clear(); changed.signalAll() }
        inner.close()
        thread?.join(2000)
    }

    private fun blockMillis(samples: FloatArray, rate: Int): Long = if (rate > 0) samples.size * 1000L / rate else 0L

    companion object {
        const val DEVICE_PROBLEM = "The phone could not play audio."
        const val FINISH_SLACK_MILLIS = 15_000L
        /** One chunk ready while another plays: a longer queue would only hold finished audio in memory and delay the next synthesis's start for nothing. */
        const val DEFAULT_AHEAD_BLOCKS = 1
    }
}
