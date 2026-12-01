package nodellm.gateway

import nodellm.core.*

/** Runs [task] on the inference worker through the global queue (master lane first); waits at most [timeoutMillis]. */
fun <T> JobEngine.control(identity: Identity, endpoint: String, timeoutMillis: Long, task: (InferenceBackend) -> T): T {
    val pending = ControlWork { backend -> task(backend) }
    val job = synchronized(lock) {
        check(!closed.get()) { "Inference engine stopped" }
        check(authorized(identity)) { "Identity revoked" }
        scheduler.submit(identity, endpoint).also { controls[it.id] = pending; lock.notifyAll() }
    }
    val value = try { pending.await(timeoutMillis) } catch (_: java.util.concurrent.TimeoutException) {
        synchronized(lock) { controls.remove(job.id); scheduler.expire(job.id) }
        throw IllegalStateException("The inference queue did not answer in time. Try again.")
    }
    @Suppress("UNCHECKED_CAST") return value as T
}

/** Runs outside the engine lock, so submissions and status calls keep answering during a sweep. The slot stays held until it ends. */
internal fun JobEngine.runControl(job: Job, control: ControlWork) {
    val success = runCatching { control.run(checkNotNull(backend) { "Inference backend unavailable" }) }.isSuccess
    synchronized(lock) { scheduler.finish(job.id, success); lock.notifyAll() }
}
