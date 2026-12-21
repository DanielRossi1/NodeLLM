package nodellm.gateway

import nodellm.core.InferenceBackend
import nodellm.core.Job
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

/** A queued engine call (tokenizer or prompt count): it produces a value, never text, and holds no generation state. */
internal class ControlWork(private val task: (InferenceBackend) -> Any?) {
    private val outcome = CompletableFuture<Any?>()
    fun run(backend: InferenceBackend) {
        try { outcome.complete(task(backend)) } catch (error: Throwable) { outcome.completeExceptionally(error) }
    }
    fun cancel() { outcome.completeExceptionally(IllegalStateException("Inference engine stopped")) }
    /** Rethrows the task's own exception so routes can map it to the same status as the other engine calls. */
    fun await(timeoutMillis: Long): Any? = try { outcome.get(timeoutMillis, TimeUnit.MILLISECONDS) }
        catch (error: ExecutionException) {
            when (val cause = error.cause) {
                is Exception -> throw cause
                // An Error from the engine task is reported as a failed call; the worker itself keeps running.
                else -> throw IllegalStateException("Inference task failed: ${cause?.javaClass?.simpleName ?: "unknown"}", cause)
            }
        }
}

/** Next queued entry the worker runs: a control task, a native job (speech, images), or a generation whose state is in [JobWork]. */
internal sealed interface Picked {
    class Control(val job: Job, val control: ControlWork) : Picked
    class Native(val job: Job, val work: NativeWork) : Picked
    class Generation(val job: Job, val data: JobWork) : Picked
}
