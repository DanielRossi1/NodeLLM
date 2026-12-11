package nodellm.gateway

import nodellm.core.*

/** Error text recorded on a job whose credential was revoked. */
const val REVOKED_MESSAGE = "Credential revoked."

/** Bounded wait for one job's new output; the engine owns the lock and the job records. */
fun JobEngine.awaitUpdate(identity: Identity, id: String, offset: Int, waitMillis: Long): JobUpdate? = synchronized(lock) {
    require(offset >= 0 && waitMillis in 0..1000)
    val deadline = System.nanoTime() + waitMillis * 1_000_000
    while (true) {
        if (!authorized(identity)) return null
        val job = scheduler.owned(identity, id) ?: return null
        val data = work[id] ?: return null
        // A job revoked while a follower waited is unavailable to it, exactly like a revoked identity (callers map null to 403).
        if (data.error == REVOKED_MESSAGE) return null
        // Output cleared on revocation: the waiter gets the update with no text instead of an exception, so the caller sees the revoked job.
        if (offset > data.output.length) return JobUpdate(job.state, "", data.output.length, data.error, data.outcome)
        val remaining = (deadline - System.nanoTime()) / 1_000_000
        if (data.output.length > offset || job.state !in setOf(JobState.QUEUED, JobState.RUNNING) || remaining <= 0)
            return JobUpdate(job.state, data.output.substring(offset), data.output.length, data.error, data.outcome)
        lock.wait(remaining.coerceAtLeast(1))
    }
    @Suppress("UNREACHABLE_CODE") null
}

/** Master-only cancellation of any job by ID, including jobs of other users. */
fun JobEngine.adminCancel(actor: Identity, channel: Channel, id: String): Boolean = synchronized(lock) {
    check(Access.mayAdminister(actor, channel))
    work[id]?.let { cancel(it.identity, id) } ?: false
}

/** Master-only queue view; the ordering is the scheduler's. */
fun JobEngine.adminJobs(actor: Identity, channel: Channel): List<Map<String, Any?>> = synchronized(lock) {
    check(Access.mayAdminister(actor, channel))
    scheduler.adminList(actor, channel).map { job ->
        val data = work[job.id]
        mapOf("id" to job.id, "userId" to job.owner, "clientId" to job.client, "endpoint" to job.endpoint,
            "state" to job.state, "elapsedMs" to (System.nanoTime() / 1_000_000 - job.submittedAt).coerceAtLeast(0),
            "priority" to scheduler.priority(job), "master" to job.master, "maximumTokens" to data?.request?.parameters?.maximumTokens,
            "temperature" to data?.request?.parameters?.temperature, "model" to data?.request?.model,
            "timeoutMillis" to data?.deadline?.timeoutMillis, "deadlineExceeded" to data?.deadline?.exceeded,
            "messageCount" to data?.request?.messages?.size, "promptTokens" to data?.outcome?.promptTokens,
            "completionTokens" to data?.outcome?.completionTokens, "timings" to data?.outcome?.timingsView(), "error" to data?.error)
    }
}
