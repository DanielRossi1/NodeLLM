package nodellm.gateway

import nodellm.core.*

/** Shown on a run that answers without tools because the loaded model cannot use them. */
internal const val NO_TOOLS_NOTICE = "This model can't use tools; answered without them."

/** Model choice when a conversation run is admitted: clients need a usable model now; the phone's master may queue for one. */
internal object RunModelAdmission {
    fun check(jobs: JobEngine, identity: Identity, request: GenerationRequest, names: List<String>): ModelCapabilities? {
        val model = jobs.models.firstOrNull { request.model == null || it.id == request.model }
        if (identity.role == Role.MASTER) {
            // Queued like /api/jobs while nothing matches; the model and its tools are resolved when the run starts.
            if (model == null && !jobs.waitsForModel()) throw ToolUnavailable("No compatible model loaded")
            return model
        }
        if (model == null) throw ToolUnavailable("No compatible model loaded")
        if (names.isNotEmpty() && !supportsTools(model)) throw ToolUnavailable("This model template does not support the verified tools")
        return model
    }
    fun supportsTools(model: ModelCapabilities) = model.tools && model.toolProtocol in ToolCallParsers.supported
}

/** Holds a master run until a matching model is loaded, then sets its tool protocol and tools from that model. Client runs never wait. */
internal class ConversationModelWait(private val jobs: JobEngine, private val update: (ConversationRun.() -> Unit) -> Unit,
                                     private val active: () -> Boolean) {
    /** False when the run ended here: cancelled, closed, or failed while waiting. */
    fun ready(run: ConversationRun): Boolean {
        if (run.identity.role != Role.MASTER) return true
        val failures = synchronized(jobs.lock) { jobs.waitFailures }
        var model = find(run)
        if (model == null) {
            jobs.modelWanted() // The same automatic load as /api/jobs; it must not block. Requested before "waiting" is visible.
            update { waitingForModel = true; deadline = Long.MAX_VALUE; event("waiting_for_model") }
        }
        val limit = System.nanoTime() + run.timeoutMillis * 1_000_000
        while (model == null) {
            if (!active()) return false
            val failure = synchronized(jobs.lock) { if (jobs.waitFailures != failures) jobs.lastWaitFailure else null }
            if (failure != null) return end(failure)
            if (System.nanoTime() >= limit) return end(NO_MODEL_ERROR)
            val loading = synchronized(jobs.lock) { jobs.switching }
            if (run.modelLoading != loading) update { modelLoading = loading }
            Thread.sleep(200)
            model = find(run)
        }
        update { waitingForModel = false; modelLoading = false; deadline = System.nanoTime() + timeoutMillis * 1_000_000; event("model_ready") }
        resolve(model)
        return true
    }
    private fun find(run: ConversationRun): ModelCapabilities? = jobs.models.firstOrNull { run.request.model == null || it.id == run.request.model }
    private fun end(message: String): Boolean {
        update { waitingForModel = false; modelLoading = false; state = "FAILED"; error = message; event("stopped", mapOf("reason" to message)) }
        return false
    }
    /** A model without tool support answers in plain text; the owner is told in one line instead of failing. */
    private fun resolve(model: ModelCapabilities) = update {
        protocol = model.toolProtocol ?: protocol
        if (schemas.isNotEmpty() && !RunModelAdmission.supportsTools(model)) {
            schemas = emptyList(); notice = NO_TOOLS_NOTICE; event("tools_unavailable")
        }
    }
}
