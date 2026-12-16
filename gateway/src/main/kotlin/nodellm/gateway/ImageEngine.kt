package nodellm.gateway

import nodellm.core.*
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Single-slot image generation over its own priority scheduler: the loaded model is either a text
 * model or a diffusion model, never both, so image work never contends with text jobs in one queue.
 * Master jobs still go first among image jobs, exactly as in the text engine.
 */
class ImageEngine(
    private val backend: ImageBackend,
    internal val attachments: Attachments,
    private val scheduler: PriorityScheduler = PriorityScheduler(QueuePolicy()),
    private val authorized: (Identity) -> Boolean = { true },
    private val randomSeed: () -> Long = { System.nanoTime() },
) : AutoCloseable {
    private class Work(
        val identity: Identity,
        val request: ImageGenerationRequest,
        @Volatile var completedSteps: Int = 0,
        @Volatile var totalSteps: Int = 0,
        @Volatile var imageId: String? = null,
        @Volatile var error: String? = null,
    )

    private val lock = Object()
    private val work = linkedMapOf<String, Work>()
    private val closed = AtomicBoolean(false)
    private val worker = Thread({ loop() }, "nodellm-images").apply { isDaemon = true; start() }

    val loaded: ImageModelInfo? get() = backend.loaded

    fun submit(identity: Identity, request: ImageGenerationRequest): Job {
        request.validate()
        check(!closed.get()) { "Image engine stopped" }
        check(authorized(identity)) { "Identity revoked" }
        check(backend.loaded != null) { "No image model loaded" }
        val resolved = request.copy(seed = request.resolvedSeed(randomSeed))
        // Enqueue and record under one lock: the worker must never see a queued job without its work record.
        return synchronized(lock) {
            scheduler.submit(identity, ENDPOINT).also {
                work[it.id] = Work(identity, resolved, totalSteps = resolved.steps)
                work.keys.removeAll { id -> !scheduler.retains(id) } // records follow the scheduler's retained jobs
                lock.notifyAll()
            }
        }
    }

    fun result(identity: Identity, id: String): Map<String, Any?>? = describe(scheduler.owned(identity, id), id)

    /** Same view for the submitter's own job, which needs no read scope (the standard images-endpoint route waits on it). */
    fun submittedResult(identity: Identity, id: String): Map<String, Any?>? = describe(scheduler.submitted(identity.userId, id), id)

    private fun describe(job: Job?, id: String): Map<String, Any?>? {
        job ?: return null
        val data = synchronized(lock) { work[id] } ?: return null
        val out = mutableMapOf<String, Any?>(
            "id" to job.id, "kind" to "image", "state" to job.state.name,
            "endpoint" to job.endpoint, "submittedAt" to job.submittedAt,
            "progress" to progressOf(data),
            "prompt" to data.request.prompt,
            "width" to data.request.width, "height" to data.request.height,
            "steps" to data.request.steps, "cfgScale" to data.request.cfgScale,
            "seed" to data.request.seed, "sampler" to data.request.sampler, "scheduler" to data.request.scheduler,
        )
        data.imageId?.let { out["imageId"] = it; out["bytes"] = attachments.store.get(data.identity.userId, it)?.bytes ?: 0L }
        data.error?.let { out["error"] = it }
        return out
    }

    private fun progressOf(data: Work): Double {
        if (data.totalSteps <= 0) return 0.0
        return (data.completedSteps.toDouble() / data.totalSteps).coerceIn(0.0, 1.0)
    }

    fun cancel(identity: Identity, id: String): Boolean {
        val queued = scheduler.owned(identity, id)?.state == JobState.QUEUED
        val cancelled = scheduler.cancel(identity, id)
        if (cancelled && !queued) backend.cancel()
        if (cancelled) synchronized(lock) { lock.notifyAll() }
        return cancelled
    }

    fun idle(): Boolean = !scheduler.busy()

    private fun loop() {
        while (!closed.get()) {
            val picked = synchronized(lock) {
                var job = scheduler.next()
                while (job == null && !closed.get()) {
                    try { lock.wait() } catch (_: InterruptedException) { return }
                    job = scheduler.next()
                }
                job
            } ?: return
            val data = synchronized(lock) { work[picked.id] }
            if (data == null) { scheduler.finish(picked.id, false); continue }
            generate(picked, data)
        }
    }

    private fun generate(job: Job, data: Work) {
        var success = false
        try {
            check(authorized(data.identity) && scheduler.live(job.id)) { "Request is no longer active" }
            val png = backend.generate(data.request, { closed.get() || !authorized(data.identity) || !scheduler.live(job.id) }) { done, total ->
                data.completedSteps = done; if (total > 0) data.totalSteps = total
            }
            check(scheduler.live(job.id)) { "Request was cancelled" }
            data.imageId = attachments.registerGenerated(data.identity.userId, png)
            success = true
        } catch (error: OutOfMemoryError) {
            data.error = ImageNotes.OUT_OF_MEMORY
        } catch (error: Exception) {
            if (scheduler.live(job.id)) data.error = error.message?.take(200) ?: ImageNotes.FAILED
        } catch (error: Throwable) {
            if (error is VirtualMachineError && error !is StackOverflowError) throw error
            if (scheduler.live(job.id)) data.error = ImageNotes.FAILED_UNEXPECTEDLY
        } finally {
            scheduler.finish(job.id, success)
            synchronized(lock) { lock.notifyAll() }
        }
    }

    @Synchronized override fun close() {
        if (!closed.compareAndSet(false, true)) return
        backend.cancel()
        synchronized(lock) { lock.notifyAll() }
        worker.interrupt()
        worker.join(5000)
    }

    companion object {
        const val ENDPOINT = "images"
    }
}
