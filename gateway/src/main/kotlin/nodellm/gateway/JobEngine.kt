package nodellm.gateway
import nodellm.core.*
import java.util.concurrent.atomic.AtomicBoolean
/** The key was revoked, expired or suspended while it was submitting: routes answer 401, not a runtime fault. */
class IdentityRevoked : IllegalStateException("Identity revoked")
class ContextBudgetExceeded : IllegalArgumentException("Maximum output must be smaller than the loaded context.")
/** Fatal VM failures end the worker; out-of-memory and stack exhaustion fail only the job that hit them. */
internal fun Throwable.endsWorker() = this is VirtualMachineError && this !is OutOfMemoryError && this !is StackOverflowError

/** Error of a client generation stopped for the node owner's own request: the client may send it again. */
const val PREEMPTED_MESSAGE = "Preempted by the node owner. Retry the request."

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
    /** Queued native jobs (speech, images): they run on this worker, in this scheduler's order, beside generation. */
    internal val natives = linkedMapOf<String, NativeWork>()
    /** Failed automatic loads for parked requests (guarded by [lock]); conversation runs waiting for a model read them. */
    internal var waitFailures = 0; internal var lastWaitFailure = ""
    internal val closed = AtomicBoolean(false); private var backendReleased = false
    /** True while a model switch runs. The engine lock is NOT held then (backend calls never run under it), but no queued job is picked. */
    internal var switching = false; private set
    private val runners = JobRunners(); private var generationEndedAt: Long? = null
    private val deadlines = JobDeadlineMonitor(::expire)
    /** Started last: the loop reads every field above, so the thread must never see one unassigned. */
    private val worker = Thread({ loop() }, "nodellm-inference").apply { isDaemon = true; start() }
    /** The audio lane's own worker: text-to-speech jobs run here, beside a generation (see [Lane]); started last for the same reason. */
    private val audioWorker = Thread({ audioLoop() }, "nodellm-audio").apply { isDaemon = true; start() }
    val models: List<ModelCapabilities> get() = backend?.models ?: emptyList()
    fun submit(identity: Identity, request: GenerationRequest, endpoint: String = Endpoints.CHAT,
               timeoutMillis: Long = JobDeadline.DEFAULT_MILLIS): Job = synchronized(lock) {
        JobDeadline.validate(timeoutMillis)
        check(!closed.get()) { "Inference engine stopped" }
        if (!authorized(identity)) throw IdentityRevoked()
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
        if (identity.role == Role.MASTER && selected != null) preemptClientsForMaster()
        // Only the master may start a load; a client's parked request waits for the master's model or its timeout.
        if (selected == null && identity.role == Role.MASTER) modelWanted()
        job
    }
    fun cancel(identity: Identity, id: String): Boolean =
        cancelJob(id, { scheduler.owned(identity, id) }) { scheduler.cancel(identity, id) }

    /** Cancels a job this identity's route submitted (timeout, disconnect, early stop): needs neither the read nor the cancel scope. */
    fun cancelOwn(identity: Identity, id: String): Boolean =
        cancelJob(id, { scheduler.submitted(identity.userId, id) }) { scheduler.cancelSubmitted(identity.userId, id) }

    private fun cancelJob(id: String, find: () -> Job?, stop: () -> Boolean): Boolean {
        var native: NativeWork? = null
        val cancelled = synchronized(lock) {
            val queued = find()?.state == JobState.QUEUED
            stop().also { cancelled ->
                if (cancelled && queued) work[id]?.lease?.finish(GenerationOutcome(FinishReason.CANCELLED, 0, 0))
                if (cancelled) native = natives[id]
                lock.notifyAll()
            }
        }
        // The native stop request runs outside the engine lock: it only flips an engine-side flag, but it is foreign code.
        native?.cancel()
        return cancelled
    }
    /**
     * Submits a native job (speech, images) to the one global queue. [work] runs on the inference worker when the
     * scheduler picks it, so master priority, endpoint/key priority, queue limits and cancellation are shared with chat.
     */
    fun submitNative(identity: Identity, endpoint: String, work: NativeWork): Job = synchronized(lock) {
        check(!closed.get()) { "Inference engine stopped" }
        if (!authorized(identity)) throw IdentityRevoked()
        scheduler.submit(identity, endpoint).also { natives[it.id] = work; prune(); lock.notifyAll() }
            .also { if (identity.role == Role.MASTER) { if (Lane.of(endpoint) == Lane.INFERENCE) preemptClientsForMaster() else preemptAudioForMaster() } }
    }

    /**
     * The master's absolute priority in the audio lane: a client synthesis (one engine, one job at a time) may run for many chunks, so when a master audio job
     * is queued the running client job is asked to stop at its next chunk and goes back to the queue to restart from scratch (its buffered output is
     * discarded, see [NativeWork]). A running master audio job is never preempted; a client job that is not restartable is left to finish.
     */
    private fun preemptAudioForMaster() {
        val running = scheduler.runningJobs().filter { Lane.of(it.endpoint) == Lane.AUDIO }
        if (running.any { it.master }) return
        running.forEach { natives[it.id]?.preempt() }
        lock.notifyAll()
    }

    /**
     * The master's absolute priority (project instructions): when a master job is queued and a client generation holds the only slot, that
     * generation is soft-stopped at its next token. It returns to the queue when it had produced no text yet, otherwise it ends
     * with [PREEMPTED_MESSAGE] (retryable) and the tokens it already produced are settled. A running master job is never preempted:
     * the new master job waits its turn in the master lane. Only inference-lane master jobs preempt: a master audio job (speech synthesis) never uses the
     * inference slot, so it must not stop a client generation. With parallel lanes the master has a lane of its own, so nothing is stopped.
     */
    private fun preemptClientsForMaster() {
        if (scheduler.clientSlots > 1) return
        val running = scheduler.runningJobs().filter { Lane.of(it.endpoint) == Lane.INFERENCE }
        if (running.any { it.master }) return
        running.forEach { job -> work[job.id]?.takeIf { !it.interrupted() }?.preempted = true }
        lock.notifyAll()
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
    /** True while a job of the inference lane (generation, speech-to-text, images, tokenizer calls) holds its slot: speech synthesis then shares the CPU with it. */
    fun inferenceActive(): Boolean = scheduler.runningCount(Lane.INFERENCE) > 0

    /** Takes the audio lane's next native job. Independent of a model switch: the voice engine is not the language model. */
    private fun nextAudio(): Picked? = scheduler.next({ natives.containsKey(it.id) }, { false }, Lane.AUDIO)?.let(::pick)
    private fun audioLoop() {
        while (!closed.get()) {
            val picked = synchronized(lock) {
                var next = nextAudio()
                while (next == null && !closed.get()) {
                    try { lock.wait() } catch (_: InterruptedException) { return }
                    next = nextAudio()
                }
                next
            } ?: return
            if (picked is Picked.Native) runNative(picked.job, picked.work)
        }
    }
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
                is Picked.Native -> runNative(picked.job, picked.work)
                is Picked.Generation -> if (scheduler.clientSlots > 1) runners.start { generate(picked.job, picked.data) } else generate(picked.job, picked.data)
            }
        }
    }

    private fun generate(job: Job, data: JobWork) {
        var success = false; var requeued = false
        try {
            check(authorized(data.identity) && scheduler.live(job.id)) { "Request is no longer active" }
            synchronized(lock) { data.started = true; data.waitingForModel = false }
            val model = data.request.model ?: models.first().id
            data.measurement.start(model, job.endpoint == Endpoints.CHAT_COMPLETIONS)
            // The KV prefix may be kept only for this same user's next request (tool-loop steps reuse it).
            val outcome = checkNotNull(backend) { "Inference backend unavailable" }.generateInLane(job.master, model, data.request.messages, data.request.parameters.copy(cacheOwner = PromptCacheOwner.of(data.identity)),
                { closed.get() || !authorized(data.identity) || !scheduler.live(job.id) || data.preempted }) { text ->
                synchronized(lock) {
                    if (!scheduler.live(job.id)) return@synchronized
                    check(authorized(data.identity)) { "Identity revoked" }
                    check(data.output.length + text.length <= 128_000) { "Output size limit exceeded" }
                    data.measurement.text(text); data.output.append(text); if (text.isNotEmpty()) data.emitted++; lock.notifyAll()
                }
            }
            synchronized(lock) {
                if (data.preempted && outcome.reason == FinishReason.CANCELLED && !data.interrupted() && scheduler.live(job.id)) {
                    if (data.output.isEmpty() && scheduler.requeue(job.id)) { data.preempted = false; data.started = false; requeued = true }
                    else { data.error = PREEMPTED_MESSAGE; data.outcome = outcome }
                } else data.outcome = if (data.interrupted()) outcome.copy(reason = FinishReason.CANCELLED) else outcome
            }
            success = !requeued && authorized(data.identity) && outcome.reason != FinishReason.CANCELLED
        } catch (error: PromptPreparationRejected) {
            // Exact prompt preparation failed before decode; no generated tokens were spent.
            synchronized(lock) { if (!data.interrupted()) data.error = error.message; data.outcome = GenerationOutcome(FinishReason.CANCELLED,0,0) }
        } catch (error: GenerationPreempted) {
            // The node owner loaded or unloaded the model under this lane: retryable like a master preemption, tokens measured so far settled.
            synchronized(lock) {
                if (!data.interrupted()) data.error = PREEMPTED_MESSAGE
                if (data.outcome == null) data.outcome = GenerationOutcome(FinishReason.CANCELLED, null, data.emitted)
            }
        } catch (error: StructuredOutputFailure) { synchronized(lock) { if (!data.interrupted()) data.error = error.message }
        } catch (error: Throwable) {
            // Any failure, including JNI linkage Errors and OutOfMemoryError, fails this job; the worker keeps serving the queue.
            if (error !is Exception) System.err.println("NodeLLM inference failed: ${error.javaClass.name}")
            synchronized(lock) {
                if (!data.interrupted()) data.error = if (error is Exception) "Inference interrupted or failed. Check the model and context." else "Inference failed unexpectedly. Check the model and free RAM."
                // Backend failure: settle what was measured, never the whole reservation. The backend reports no token count on a throw, so the
                // streamed text pieces stand in: the llama piece callback delivers one piece per sampled token, so pieces approximate tokens (at most one each).
                if (data.outcome == null) data.outcome = GenerationOutcome(FinishReason.CANCELLED, null, data.emitted)
            }
            if (error.endsWorker()) throw error
        } finally {
            // A preempted job went back to the queue: its reservation, measurement and slot stay as they are until it runs again.
            if (requeued) synchronized(lock) { lock.notifyAll() } else finishGeneration(job, data, success)
        }
    }

    private fun finishGeneration(job: Job, data: JobWork, succeeded: Boolean) {
        var success = succeeded
        val sample = synchronized(lock) {
            expire()
            if (!authorized(data.identity)) { data.output.clear(); data.error = REVOKED_MESSAGE }
            runCatching { data.lease.finish(data.outcome) }.onFailure { data.error = "Token usage could not be saved."; success = false }
            val measuredSample = data.measurement.finish(data.outcome); scheduler.finish(job.id, success); generationEndedAt = clock(); prune(); lock.notifyAll(); measuredSample
        }
        // Activity persistence does file IO: it must not hold the engine lock that submit/cancel/result need.
        sample?.let { runCatching { measured(data.identity, it) } }
    }

    /** Called by the independent monitor; tests supply a monotonic clock without waiting ten minutes. */
    internal fun expire() = synchronized(lock) {
        work.forEach { (id, data) -> data.expire(scheduler, id, clock) }
        lock.notifyAll()
    }
    /** Queued work without engine state can only come from outside [submit]: it is failed here, so the worker keeps running. */
    private fun pick(job: Job): Picked? = controls.remove(job.id)?.let { Picked.Control(job, it) }
        ?: natives[job.id]?.let { Picked.Native(job, it) }
        ?: work[job.id]?.let { Picked.Generation(job, it) }
        ?: run { scheduler.finish(job.id, false); nextJob()?.let(::pick) }

    private fun prune() { work.keys.filter { !scheduler.retains(it) }.forEach { work.remove(it) }; natives.keys.removeAll { !scheduler.retains(it) } }
    @Synchronized override fun close() {
        synchronized(lock) { closed.set(true); work.forEach { (id, data) -> data.interrupt(scheduler, id) }; controls.values.forEach { it.cancel() }; controls.clear(); val stopping = natives.values.toList(); lock.notifyAll(); stopping }.forEach { it.cancel() }
        deadlines.close()
        worker.interrupt(); audioWorker.interrupt(); worker.join(5000); audioWorker.join(5000)
        check(!worker.isAlive && !audioWorker.isAlive && runners.joinAll(5000)) { "Inference worker did not stop; backend remains owned" }
        if (!backendReleased) { backend?.close(); backendReleased = true }
    }
}
