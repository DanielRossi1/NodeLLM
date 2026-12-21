package nodellm.gateway

import nodellm.core.*

/**
 * Image generation as native jobs in the node's one global queue ([JobEngine.submitNative]): master jobs go first,
 * endpoint and key priorities apply, and an image job waits for the running chat job exactly like any other request.
 * This class keeps only the image-specific state (request, progress, result); scheduling lives in the [JobEngine].
 */
class ImageEngine(
    private val backend: ImageBackend,
    internal val attachments: Attachments,
    private val jobs: JobEngine,
    private val authorized: (Identity) -> Boolean = { true },
    private val randomSeed: () -> Long = { System.nanoTime() },
) {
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
    private val scheduler get() = jobs.scheduler

    val loaded: ImageModelInfo? get() = backend.loaded

    fun submit(identity: Identity, request: ImageGenerationRequest): Job {
        request.validate()
        if (!authorized(identity)) throw IdentityRevoked()
        check(backend.loaded != null) { "No image model loaded" }
        val resolved = request.copy(seed = request.resolvedSeed(randomSeed))
        val data = Work(identity, resolved, totalSteps = resolved.steps)
        // The task closes over its own record, so the worker never needs a lookup that could run before the record is stored.
        val native = NativeWork({ cancelled -> generate(data, cancelled) }, { running -> if (running) backend.cancel() })
        return jobs.submitNative(identity, ENDPOINT, native).also {
            synchronized(lock) { work[it.id] = data; work.keys.removeAll { id -> !scheduler.retains(id) } } // records follow the scheduler's retained jobs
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

    /** Cancels the image job [identity]'s route submitted (client gone, timeout); needs no cancel scope. */
    fun cancelOwn(identity: Identity, id: String): Boolean = jobs.cancelOwn(identity, id)

    /** True while no job of the shared queue is queued or running. */
    fun idle(): Boolean = jobs.idle()

    private fun generate(data: Work, cancelled: () -> Boolean): Boolean {
        try {
            check(authorized(data.identity) && !cancelled()) { "Request is no longer active" }
            val png = backend.generate(data.request, { cancelled() || !authorized(data.identity) }) { done, total ->
                data.completedSteps = done; if (total > 0) data.totalSteps = total
            }
            check(!cancelled()) { "Request was cancelled" }
            data.imageId = attachments.registerGenerated(data.identity.userId, png)
            return true
        } catch (error: OutOfMemoryError) {
            data.error = ImageNotes.OUT_OF_MEMORY
        } catch (error: Exception) {
            if (!cancelled()) data.error = error.message?.take(200) ?: ImageNotes.FAILED
        } catch (error: Throwable) {
            if (error is VirtualMachineError && error !is StackOverflowError) throw error
            if (!cancelled()) data.error = ImageNotes.FAILED_UNEXPECTEDLY
        }
        return false
    }

    companion object {
        const val ENDPOINT = Endpoints.IMAGES
    }
}
