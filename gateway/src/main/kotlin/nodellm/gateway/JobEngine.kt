package nodellm.gateway
import nodellm.core.*
import java.util.concurrent.atomic.AtomicBoolean
class ContextBudgetExceeded : IllegalArgumentException("Maximum output must be smaller than the loaded context.")
/** Fatal VM failures end the worker; out-of-memory and stack exhaustion fail only the job that hit them. */
private fun Throwable.endsWorker() = this is VirtualMachineError && this !is OutOfMemoryError && this !is StackOverflowError

class JobEngine(val scheduler: PriorityScheduler, internal val backend: InferenceBackend?,
                internal val authorized: (Identity) -> Boolean = { true },
                private val admission: (Identity, GenerationRequest) -> TokenLease = { _, _ -> TokenLease {} },
                private val measured: (Identity, ActivitySample) -> Unit = { _, _ -> },
                internal val clock: () -> Long = { System.nanoTime() / 1_000_000 },
                /** Called (without the engine lock held) when a master request is parked because no model is loaded; it must not block. */
                internal val modelWanted: () -> Unit = {},
                /** True on the phone: a request with no model loaded waits in the queue. Without it (host dev server) it fails fast. */
                internal val queuesWithoutModel: Boolean = false) : AutoCloseable {
    internal val lock = Object(); internal val work = linkedMapOf<String, JobWork>()
    internal val controls = linkedMapOf<String, ControlWork>()
    /** Failed automatic loads for parked requests (guarded by [lock]); conversation runs waiting for a model read them. */
    internal var waitFailures = 0; internal var lastWaitFailure = ""
    internal val closed = AtomicBoolean(false); private var backendReleased = false
    /** True while a model switch runs. The engine lock is NOT held then (backend calls never run under it), but no queued job is picked. */
    internal var switching = false; private set
    private val runners = JobRunners(); private var generationEndedAt: Long? = null
    private val deadlines = JobDeadlineMonitor(::expire)
    /** Started last: the loop reads every field above, so the thread must never see one unassigned. */
    private val worker = Thread({ loop() }, "nodellm-inference").apply { isDaemon = true; start() }
    val models: List<ModelCapabilities> get() = backend?.models ?: emptyList()
    fun submit(identity: Identity, request: GenerationRequest, endpoint: String = Endpoints.CHAT,
               timeoutMillis: Long = JobDeadline.DEFAULT_MILLIS): Job = synchronized(lock) {
        JobDeadline.validate(timeoutMillis)
        check(!closed.get()) { "Inference engine stopped" }
        check(authorized(identity)) { "Identity revoked" }
        val selected = models.firstOrNull { it.id == request.model || request.model == null }
        // Nothing loaded or a switch running: the request waits in the queue for its model instead of failing.
        if (selected == null && !waitsForModel()) throw IllegalArgumentException("No matching model loaded")
        selected?.contextSize?.let { context ->
            if (request.parameters.maximumTokens >= context) throw ContextBudgetExceeded()
        }
        val lease = admission(identity, request)
        val job = try { scheduler.submit(identity, endpoint) } catch (error: Exception) { lease.refuse(); throw error }
        work[job.id] = JobWork(identity, request, JobDeadline(timeoutMillis, clock), lease = lease).also { it.waitingForModel = selected == null; it.reasoningPrefilled = ReasoningStart.prefilled(models, request) }
        prune(); lock.notifyAll()
        // Only the master may start a load; a client's parked request waits for the master's model or its timeout.
        if (selected == null && identity.role == Role.MASTER) modelWanted()
        job
    }
    fun cancel(identity: Identity, id: String): Boolean = synchronized(lock) {
        val queued = scheduler.owned(identity, id)?.state == JobState.QUEUED
        scheduler.cancel(identity, id).also { cancelled ->
            if (cancelled && queued) work[id]?.lease?.finish(GenerationOutcome(FinishReason.CANCELLED, 0, 0))
            lock.notifyAll()
        }
    }
    fun idle(): Boolean = synchronized(lock) { !scheduler.busy { parked(it) } }
    fun waiting(): Boolean = synchronized(lock) { scheduler.waiting() }
    /** Milliseconds (engine clock) since the last generation ended; null when none has ended. Control jobs do not count. */
    fun millisSinceGenerationEnd(): Long? = synchronized(lock) { generationEndedAt?.let { clock() - it } }
    /** True while a model switch (load, restore or unload) runs; a parked request is served when it completes. */
    fun switchingModel(): Boolean = synchronized(lock) { switching }
    /** Switches the resident model. Only the state flag is set under [lock]; [action] calls the backend outside it (lock order: backend, then engine). */
    fun reconfigure(action: () -> Unit) {
        synchronized(lock) {
            check(!closed.get()) { "Inference engine stopped" }
            if (switching || !idle()) throw ModelSwitchBusy("Wait for jobs to finish before switching models.")
            switching = true
        }
        try { action() } finally { synchronized(lock) { switching = false; lock.notifyAll() } }
    }
    private fun nextPicked(): Picked? = if (switching) null else nextJob()?.let(::pick)
    private fun loop() {
        while (!closed.get()) {
            val picked = synchronized(lock) {
                expire()
                var next = nextPicked()
                while (next == null && !closed.get()) {
                    try { lock.wait() } catch (_: InterruptedException) { return }
                    expire(); next = nextPicked()
                }
                next
            } ?: return
            when (picked) {
                is Picked.Control -> runControl(picked.job, picked.control)
                is Picked.Generation -> if (scheduler.clientSlots > 1) runners.start { generate(picked.job, picked.data) } else generate(picked.job, picked.data)
            }
        }
    }

    private fun generate(job: Job, data: JobWork) {
        var success = false
        try {
            check(authorized(data.identity) && scheduler.live(job.id)) { "Request is no longer active" }
            synchronized(lock) { data.started = true; data.waitingForModel = false }
            val model = data.request.model ?: models.first().id
            data.measurement.start(model, job.endpoint == Endpoints.CHAT_COMPLETIONS)
            // The KV prefix may be kept only for this same user's next request (tool-loop steps reuse it).
            val outcome = checkNotNull(backend) { "Inference backend unavailable" }.generateInLane(job.master, model, data.request.messages, data.request.parameters.copy(cacheOwner = PromptCacheOwner.of(data.identity)),
                { closed.get() || !authorized(data.identity) || !scheduler.live(job.id) }) { text ->
                synchronized(lock) {
                    if (!scheduler.live(job.id)) return@synchronized
                    check(authorized(data.identity)) { "Identity revoked" }
                    check(data.output.length + text.length <= 128_000) { "Output size limit exceeded" }
                    data.measurement.text(text); data.output.append(text); lock.notifyAll()
                }
            }
            synchronized(lock) { data.outcome = if (data.interrupted()) outcome.copy(reason = FinishReason.CANCELLED) else outcome }
            success = authorized(data.identity) && outcome.reason != FinishReason.CANCELLED
        } catch (error: PromptPreparationRejected) {
            // Exact prompt preparation failed before decode; no generated tokens were spent.
            synchronized(lock) { if (!data.interrupted()) data.error = error.message; data.outcome = GenerationOutcome(FinishReason.CANCELLED,0,0) }
        } catch (error: StructuredOutputFailure) { synchronized(lock) { if (!data.interrupted()) data.error = error.message }
        } catch (error: Throwable) {
            // Any failure, including JNI linkage Errors and OutOfMemoryError, fails this job; the worker keeps serving the queue.
            if (error !is Exception) System.err.println("NodeLLM inference failed: ${error.javaClass.name}")
            synchronized(lock) {
                if (!data.interrupted()) data.error = if (error is Exception) "Inference interrupted or failed. Check the model and context." else "Inference failed unexpectedly. Check the model and free RAM."
                if (data.outcome == null) data.outcome = GenerationOutcome(FinishReason.CANCELLED,0,0) // backend failure: no counters, settle as no tokens spent
            }
            if (error.endsWorker()) throw error
        } finally {
            val sample = synchronized(lock) {
                expire()
                if (!authorized(data.identity)) { data.output.clear(); data.error = REVOKED_MESSAGE }
                runCatching { data.lease.finish(data.outcome) }.onFailure { data.error = "Token usage could not be saved."; success = false }
                val measuredSample = data.measurement.finish(data.outcome); scheduler.finish(job.id, success); generationEndedAt = clock(); prune(); lock.notifyAll(); measuredSample
            }
            // Activity persistence does file IO: it must not hold the engine lock that submit/cancel/result need.
            sample?.let { runCatching { measured(data.identity, it) } }
        }
    }

    /** Called by the independent monitor; tests supply a monotonic clock without waiting ten minutes. */
    internal fun expire() = synchronized(lock) {
        work.forEach { (id, data) -> data.expire(scheduler, id, clock) }
        lock.notifyAll()
    }
    /** Queued work without engine state can only come from outside [submit]: it is failed here, so the worker keeps running. */
    private fun pick(job: Job): Picked? = controls.remove(job.id)?.let { Picked.Control(job, it) }
        ?: work[job.id]?.let { Picked.Generation(job, it) }
        ?: run { scheduler.finish(job.id, false); nextJob()?.let(::pick) }

    private fun prune() { work.keys.filter { !scheduler.retains(it) }.forEach { work.remove(it) } }
    @Synchronized override fun close() {
        synchronized(lock) { closed.set(true); work.forEach { (id, data) -> data.interrupt(scheduler, id) }; controls.values.forEach { it.cancel() }; controls.clear(); lock.notifyAll() }
        deadlines.close()
        worker.interrupt(); worker.join(5000)
        check(!worker.isAlive && runners.joinAll(5000)) { "Inference worker did not stop; backend remains owned" }
        if (!backendReleased) { backend?.close(); backendReleased = true }
    }
}
