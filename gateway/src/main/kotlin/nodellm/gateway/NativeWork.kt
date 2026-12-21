package nodellm.gateway

import nodellm.core.Job

/**
 * A native job in the global queue (speech-to-text, image generation): a blocking call that is neither generation nor a
 * short control call. It runs on the inference worker when [JobEngine.scheduler] picks it, so it is ordered by the same
 * priorities, limits and cancellation as every other job and never runs beside another job unless the slot count allows it.
 *
 * [task] receives a probe that turns true once the job was cancelled, expired or the engine stopped, and returns whether
 * the work succeeded; throwing fails the job. [onCancel] asks the native call to stop: `running` is true when [task] had
 * started, false when the job was still queued (then it never starts and only waiters need releasing).
 */
class NativeWork(private val task: (cancelled: () -> Boolean) -> Boolean, private val onCancel: (running: Boolean) -> Unit = {},
                 /**
                  * Makes the job preemptible by a master job of its lane: when the master needs the slot, [preempted] turns true, the task must stop at its
                  * next safe point (returning false without settling its caller), and the engine requeues the job after calling this to discard
                  * partial output, so it starts again from scratch. Null: never preempted.
                  */
                 private val restart: (() -> Unit)? = null) {
    @Volatile private var started = false
    @Volatile var preempted = false; private set
    internal val preemptible: Boolean get() = restart != null
    internal fun preempt() { if (preemptible) preempted = true }
    internal fun restartAfterPreemption() { restart?.invoke(); preempted = false; started = false }
    internal fun run(cancelled: () -> Boolean): Boolean { started = true; return task(cancelled) }
    internal fun cancel() = onCancel(started)
    /** A preempted job that can no longer be requeued (cancelled or expired meanwhile) will not run again: release its waiters as for a job cancelled while queued. */
    internal fun abandonPreempted() { started = false; preempted = false; onCancel(false) }
}

/** Runs [work] outside the engine lock; the slot stays held until the native call returns, as for a cancelled generation. */
internal fun JobEngine.runNative(job: Job, work: NativeWork) {
    var success = false
    var fatal: Throwable? = null
    var requeued = false
    try {
        val cancelled = { closed.get() || !scheduler.live(job.id) }
        if (cancelled()) { work.cancel(); return }
        success = work.run(cancelled) && !cancelled()
        // Preempted by a master job: back to the queue (original place) with its partial output discarded; the slot is released by the requeue.
        if (!success && work.preempted) synchronized(lock) { if (scheduler.requeue(job.id)) { work.restartAfterPreemption(); requeued = true; lock.notifyAll() } }
        if (!success && work.preempted && !requeued) work.abandonPreempted()
    } catch (error: Throwable) {
        if (error !is Exception) System.err.println("NodeLLM native job failed: ${error.javaClass.name}")
        if (error.endsWorker()) fatal = error
    } finally {
        if (!requeued) synchronized(lock) { natives.remove(job.id); scheduler.finish(job.id, success); lock.notifyAll() }
    }
    fatal?.let { throw it }
}
