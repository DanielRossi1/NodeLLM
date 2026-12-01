package nodellm.gateway

import nodellm.core.*

/** A model switch refused because jobs are running or another switch is in progress: it clears by itself, so a parked wake retries it. */
class ModelSwitchBusy(message: String) : IllegalStateException(message)

/** Shown when a queued request expired before any model was loaded for it. */
internal const val NO_MODEL_ERROR = "No model was loaded before the wait ended. Load a model, then send the request again."

/** A request with no matching model may be queued: a switch is running, or this engine queues while nothing is loaded. */
internal fun JobEngine.waitsForModel(): Boolean = switching || (queuesWithoutModel && models.isEmpty())

/** Ends every request still parked for a model with [message]; used when the master's automatic load fails. */
fun JobEngine.failWaiting(message: String) = synchronized(lock) {
    work.forEach { (id, data) -> data.failWaiting(scheduler, id, message) }
    waitFailures++; lastWaitFailure = message
    lock.notifyAll()
}

/** True while a master request is queued or running; background measurements yield to it. */
fun JobEngine.masterBusy(): Boolean = synchronized(lock) { scheduler.masterWaiting() }

/** A request can run once a loaded model matches it; a request naming no model takes whichever model is loaded. */
internal fun JobEngine.modelReady(request: GenerationRequest): Boolean = models.any { it.id == request.model || request.model == null }

/** True when the request is still waiting for a model, so it never reached the runtime. */
internal fun JobEngine.neverStarted(identity: Identity, id: String): Boolean = result(identity, id)?.get("waitingForModel") == true

/** Retry hint for clients whose request waited the whole completion timeout without a model. */
internal fun modelNotLoadedReply(): Reply = Reply.error(503, "MODEL_NOT_LOADED", "No model was loaded in time. Load a model in the app, then retry.")
    .copy(headers = mapOf("Retry-After" to "30"))

/** Generation requests waiting for a model stay queued without blocking the lane: they are skipped until a model is ready. */
internal fun JobEngine.parked(job: Job): Boolean = work[job.id]?.let { it.waitingForModel && !modelReady(it.request) } == true
