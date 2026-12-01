package nodellm.gateway

import nodellm.core.*

/** Job status as served to clients. "phase" is WAITING_FOR_MODEL while a request is parked, otherwise its queue state. */
fun JobEngine.result(identity: Identity, id: String): Map<String, Any?>? = synchronized(lock) {
    expire()
    val job = scheduler.owned(identity, id) ?: return null
    val data = work[id] ?: return null
    val waiting = data.waitingForModel && !data.started
    mapOf("id" to job.id, "state" to job.state, "output" to data.output.toString(),
        "error" to data.error, "outcome" to data.outcome, "timings" to data.outcome?.timingsView(), "timeoutMillis" to data.deadline.timeoutMillis,
        "remainingMillis" to data.deadline.remaining(clock), "deadlineExceeded" to data.deadline.exceeded,
        "waitingForModel" to waiting, "modelLoading" to (waiting && switching),
        "phase" to if (waiting) "WAITING_FOR_MODEL" else job.state.name, "reasoningPrefilled" to data.reasoningPrefilled)
}

/** Start reply of a job: the job's fields as before, plus the reasoning decision the client must render with. */
fun JobEngine.admission(job: Job): Map<String, Any?> = synchronized(lock) {
    mapOf("id" to job.id, "owner" to job.owner, "client" to job.client, "endpoint" to job.endpoint, "submittedAt" to job.submittedAt,
        "sequence" to job.sequence, "state" to job.state, "master" to job.master, "reasoningPrefilled" to (work[job.id]?.reasoningPrefilled ?: false))
}
