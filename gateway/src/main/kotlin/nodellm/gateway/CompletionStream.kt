package nodellm.gateway

import nodellm.core.JobState
import java.io.InputStream
import java.util.ArrayDeque
import java.util.concurrent.ScheduledFuture

/**
 * Pull-based SSE with bounded output and no producer thread. The session (slot and job) ends exactly once: at the terminal
 * frame, on failure, on close, or when no reader has come back within [idleMillis] (client gone: the job is cancelled).
 */
class CompletionStream(private val session: CompletionSession, private val format: SseFormat = ChatCompletionSse(false),
                       idleMillis: Long = DEFAULT_IDLE_MILLIS) : InputStream() {
    private val pending = ArrayDeque<ByteArray>()
    private var frame = byteArrayOf()
    private var cursor = 0
    @Volatile private var terminal = false
    @Volatile private var closed = false
    private val gate = Any()
    private var readers = 0
    private var lastActivity = System.nanoTime()
    private val idleNanos = idleMillis * 1_000_000
    private var watch: ScheduledFuture<*>? = null
    init {
        add(format.start(session))
        watch = StreamWatch.every(maxOf(10L, idleMillis / 4)) { abandonIfIdle() }
    }

    override fun read(): Int = guarded { if (ensureFrame()) frame[cursor++].toInt() and 255 else -1 }
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        require(offset >= 0 && length >= 0 && offset <= buffer.size - length)
        if (length == 0) return 0
        return guarded {
            if (!ensureFrame()) -1
            else minOf(length, frame.size - cursor).also { count -> frame.copyInto(buffer, offset, cursor, cursor + count); cursor += count }
        }
    }

    private fun ensureFrame(): Boolean {
        if (closed) return false
        if (cursor < frame.size) return true
        if (pending.isEmpty() && !terminal) advance()
        if (pending.isEmpty()) return false
        frame = pending.removeFirst(); cursor = 0
        return true
    }

    private fun advance() {
        val update = try { session.next() } catch (_: RuntimeException) {
            return fail("GENERATION_FAILED", "The response stream failed. The generation was cancelled.")
        }
        if (update == null) return fail("IDENTITY_REVOKED", "Credential revoked or job unavailable.")
        if (update.text.isNotEmpty()) add(format.delta(session, update.text))
        if (update.terminal) {
            if (update.state == JobState.COMPLETED) { add(format.finish(session, update.outcome)); session.complete(); end() }
            else return fail("GENERATION_FAILED", update.error ?: "Generation cancelled or interrupted.")
        }
        if (pending.isEmpty()) pending.add(": keep-alive\n\n".toByteArray())
    }

    private fun add(frames: List<String>) = frames.forEach { pending.add(it.toByteArray(Charsets.UTF_8)) }
    private fun fail(code: String, message: String) { add(format.failure(code, message)); session.close(); end() }
    private fun end() { terminal = true; watch?.cancel(false) }

    /** Marks an active read so the idle watch never counts a long generation wait as abandonment. */
    private inline fun <T> guarded(action: () -> T): T {
        synchronized(gate) { readers++ }
        try { return action() } finally { synchronized(gate) { readers--; lastActivity = System.nanoTime() } }
    }

    private fun abandonIfIdle() {
        val abandoned = synchronized(gate) {
            if (closed || terminal || readers > 0 || System.nanoTime() - lastActivity < idleNanos) false
            else { closed = true; true }
        }
        // The timer only detects; the close (which cancels generation) runs on the watch pool so a slow cancel cannot stall other streams.
        if (abandoned) StreamWatch.async { end(); session.close() }
    }

    override fun close() {
        synchronized(gate) { closed = true }
        end()
        session.close()
    }

    companion object {
        /** A server write stalled this long means the client is gone; no reader means no delivery. */
        const val DEFAULT_IDLE_MILLIS = 30_000L
    }
}
