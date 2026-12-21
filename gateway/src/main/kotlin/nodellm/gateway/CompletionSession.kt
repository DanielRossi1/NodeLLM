package nodellm.gateway

import nodellm.core.FinishReason
import nodellm.core.GenerationOutcome
import nodellm.core.Identity
import nodellm.core.JobState
import java.util.concurrent.atomic.AtomicBoolean

class CompletionSession(private val engine: JobEngine, private val identity: Identity,
                        val id: String, val model: String, timeoutMillis: Long,
                        private val release: () -> Unit = {}, stops: List<String> = emptyList(),
                        private var prefix: String = "") : AutoCloseable {
    val created = System.currentTimeMillis() / 1000
    private val deadline = System.nanoTime() + timeoutMillis * 1_000_000
    private var offset = 0
    private val closed = AtomicBoolean()
    private val filter = StopFilter(stops)
    val matchedStop get() = filter.matched

    /** Next update with stop sequences applied; a match cancels the job and ends as a normal STOP. */
    fun next(): JobUpdate? {
        val update = raw() ?: return null
        val wasStopped = filter.stopped
        val generated = filter.accept(update.text) + if (update.terminal && !filter.stopped) filter.finish() else ""
        // Framing accompanies actual visible text only; empty completion/failure must not create content.
        val text = if (generated.isNotEmpty() && prefix.isNotEmpty()) (prefix + generated).also { prefix = "" } else generated
        if (filter.stopped && !wasStopped) engine.cancelOwn(identity, id)
        if (!update.terminal) return update.copy(text = text)
        if (filter.stopped) return update.copy(state = JobState.COMPLETED, text = text, error = null,
            outcome = (update.outcome ?: settledOutcome())?.copy(reason = FinishReason.STOP) ?: GenerationOutcome(FinishReason.STOP))
        return update.copy(text = text)
    }
    /** A cancelled job turns terminal before the runtime returns its counters; wait for them briefly. */
    private fun settledOutcome(): GenerationOutcome? {
        val deadline = System.nanoTime() + 2_000_000_000L
        while (System.nanoTime() < deadline) {
            (engine.result(identity, id)?.get("outcome") as? GenerationOutcome)?.let { return it }
            Thread.sleep(10)
        }
        return null
    }
    private fun raw(): JobUpdate? {
        val remaining = (deadline - System.nanoTime()) / 1_000_000
        if (remaining <= 0) {
            close()
            return JobUpdate(JobState.INTERRUPTED, "", offset, "Request timed out. The job was cancelled.", null)
        }
        return engine.awaitUpdate(identity, id, offset, minOf(1000, remaining)).also {
            if (it != null) offset = it.nextOffset
        }
    }
    /** The job reached its terminal state: free the slot once, without cancelling work that already finished. */
    fun complete() {
        if (closed.compareAndSet(false, true)) release()
    }
    /** Cancels the job if it still runs (client gone, error), then frees the slot; later calls do nothing. */
    override fun close() {
        if (closed.compareAndSet(false, true)) try { engine.cancelOwn(identity, id) } finally { release() }
    }
}
