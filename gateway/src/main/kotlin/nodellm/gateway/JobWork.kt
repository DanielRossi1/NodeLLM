package nodellm.gateway

import nodellm.core.*

internal data class JobWork(val identity: Identity, val request: GenerationRequest, val deadline: JobDeadline,
                        val output: StringBuilder = StringBuilder(), var error: String? = null,
                        var outcome: GenerationOutcome? = null, val measurement: JobMeasurement = JobMeasurement(), val lease: TokenLease = TokenLease {}) {
    private var shutdown = false
    /** Set at submission while no matching model is loaded; cleared when the runtime starts the request. */
    @Volatile var waitingForModel = false
    /** True once the runtime has taken the request; a request that never started can report MODEL_NOT_LOADED. */
    @Volatile var started = false
    /** Set when the master needs the slot: the generation stops at its next token (see JobEngine.preemptClientsForMaster). */
    @Volatile var preempted = false
    /** Non-empty text pieces streamed so far (guarded by the engine lock): the measured count settled when the runtime fails mid-generation. */
    var emitted = 0
    /** Reasoning block opened by the template for this turn, decided once at submission (see [ReasoningStart]). */
    @Volatile var reasoningPrefilled = false
    fun interrupted() = shutdown || deadline.exceeded
    fun interrupt(scheduler: PriorityScheduler, id: String) {
        val previous = scheduler.expire(id) ?: return
        shutdown = true
        error = "The service stopped. This request was interrupted and will not be run again."
        outcome = outcome?.copy(reason = FinishReason.CANCELLED)
        if (previous.state == JobState.QUEUED) settleNeverStarted("The service stopped; token usage could not be saved.")
    }
    fun expire(scheduler: PriorityScheduler, id: String, clock: () -> Long) {
        if (!scheduler.live(id) || !deadline.expire(clock)) return
        val previous = scheduler.expire(id) ?: return
        error = if (waitingForModel) NO_MODEL_ERROR else JobDeadline.ERROR
        outcome = outcome?.copy(reason = FinishReason.CANCELLED)
        // A queued request never reached the runtime; settle its reservation exactly once.
        if (previous.state == JobState.QUEUED) settleNeverStarted("Request expired; token usage could not be saved.")
    }
    /** Ends a request still parked for a model (its automatic load failed); it never reached the runtime. */
    fun failWaiting(scheduler: PriorityScheduler, id: String, message: String) {
        if (!waitingForModel || started || !scheduler.live(id)) return
        val previous = scheduler.expire(id) ?: return
        error = message; waitingForModel = false
        if (previous.state == JobState.QUEUED) settleNeverStarted("Request ended; token usage could not be saved.")
    }
    private fun settleNeverStarted(failure: String) {
        outcome = GenerationOutcome(FinishReason.CANCELLED, 0, 0)
        runCatching { lease.finish(outcome) }.onFailure { error = failure }
    }
}
