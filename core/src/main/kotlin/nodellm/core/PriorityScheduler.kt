package nodellm.core

import java.util.UUID

/**
 * Inference slots. Cancellation retains a slot until its worker exits. Master jobs form a FIFO lane chosen before any
 * client; the engine soft-stops a running client generation for a waiting master job (see JobEngine, [requeue]), never a master job. With one client slot (the default) a single job runs at a time; with more,
 * up to [clientSlots] client jobs and one master job run together (SlotAdmission, docs/continuous-batching.md).
 */
class PriorityScheduler(
    private val policy: QueuePolicy,
    private val limits: QueueLimits = QueueLimits(),
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 }
) {
    private val jobs = linkedMapOf<String, Job>()
    private var sequence = 0L
    private val running = linkedSetOf<String>()
    private val exclusiveRunning = mutableSetOf<String>()
    /** Client jobs that may run together; set from the loaded runtime (InferenceBackend.parallelSlots). */
    var clientSlots: Int = 1
        @Synchronized get
        @Synchronized set(value) { require(value in 1..ParallelSlots.MAXIMUM) { "Invalid parallel slots" }; field = value }

    @Synchronized fun masterWaiting(): Boolean = jobs.values.any { it.master && it.state in setOf(JobState.QUEUED, JobState.RUNNING) }
    /** Queued work counts as busy unless [excluded] (for example, requests parked until a model loads). */
    @Synchronized fun busy(excluded: (Job) -> Boolean = { false }): Boolean = running.isNotEmpty() || jobs.values.any { it.state == JobState.QUEUED && !excluded(it) }
    @Synchronized fun waiting(): Boolean = jobs.values.any { it.state == JobState.QUEUED }

    @Synchronized
    fun submit(identity: Identity, endpoint: String): Job {
        check("inference:submit" in identity.scopes) { "Missing inference:submit scope" }
        require(endpoint.isNotBlank())
        val master = identity.role == Role.MASTER
        val queued = jobs.values.filter { it.state == JobState.QUEUED && it.master == master }
        if (master && queued.size >= limits.maximumMasterQueued)
            throw QueueFull("Master queue limit reached")
        if (!master && queued.size >= limits.maximumQueued)
            throw QueueFull("Global queue limit reached")
        val outstanding = jobs.values.count {
            !it.master && it.owner == identity.userId && (it.state == JobState.QUEUED || it.id in running)
        }
        if (!master && outstanding >= limits.maximumOutstandingPerUser)
            throw QueueFull("User outstanding request limit reached")
        val job = Job(UUID.randomUUID().toString(), identity.userId, identity.clientId,
            endpoint, clock(), sequence++, master = master)
        jobs[job.id] = job
        prune()
        return job
    }

    /**
     * Picks the best queued job that [runnable] accepts and that may start now; the master lane still goes first.
     * An [exclusive] job (one that needs the whole runtime) starts only when nothing runs, and nothing starts beside it.
     */
    @Synchronized
    fun next(runnable: (Job) -> Boolean = { true }, exclusive: (Job) -> Boolean = { false }, lane: Lane = Lane.INFERENCE): Job? {
        val now = clock()
        val queued = jobs.values.filter { it.state == JobState.QUEUED && Lane.of(it.endpoint) == lane && runnable(it) }
        // The audio lane runs one job at a time (master first); only the inference lane has the parallel slots and exclusive controls.
        val inLane = running.map { jobs.getValue(it) }.filter { Lane.of(it.endpoint) == lane }
        val selected = SlotAdmission.pick(queued, inLane, lane == Lane.INFERENCE && exclusiveRunning.isNotEmpty(), if (lane == Lane.INFERENCE) clientSlots else 1, exclusive) { candidates ->
            candidates.maxWithOrNull(compareBy<Job> { score(it, now) }.thenBy { -it.sequence }) } ?: return null
        running += selected.id
        if (exclusive(selected)) exclusiveRunning += selected.id
        return selected.copy(state = JobState.RUNNING).also { jobs[it.id] = it }
    }

    /** Jobs holding a slot now (a cancelled job keeps its slot until its worker exits). */
    @Synchronized fun runningCount(lane: Lane = Lane.INFERENCE): Int = running.count { Lane.of(jobs.getValue(it).endpoint) == lane }

    @Synchronized
    fun finish(id: String, success: Boolean) {
        check(id in running) { "Job does not own the inference slot" }
        val current = jobs.getValue(id)
        if (current.state in setOf(JobState.QUEUED, JobState.RUNNING))
            jobs[id] = current.copy(state = if (success) JobState.COMPLETED else JobState.FAILED, finishedAt = clock())
        running -= id; exclusiveRunning -= id
        prune()
    }

    /** A caller's own request to cancel: it needs the cancel scope and read access to the job. */
    @Synchronized
    fun cancel(identity: Identity, id: String): Boolean {
        if ("jobs:cancel" !in identity.scopes) return false
        return stop(owned(identity, id))
    }

    /** Engine-internal cancel of a job [userId] submitted through a route (timeout, disconnect): no caller scope applies. */
    @Synchronized fun cancelSubmitted(userId: String, id: String): Boolean = stop(submitted(userId, id))

    private fun stop(job: Job?): Boolean {
        if (job == null || job.state !in setOf(JobState.QUEUED, JobState.RUNNING)) return false
        jobs[job.id] = job.copy(state = JobState.CANCELLED, finishedAt = clock())
        return true
    }

    /** Jobs holding a slot now, oldest first. */
    @Synchronized fun runningJobs(): List<Job> = running.map { jobs.getValue(it) }

    /**
     * Returns a running job to the queue at its original place (preemption by the master): the slot is released and the job
     * is picked again by the normal rules. False when the job no longer runs or was cancelled meanwhile.
     */
    @Synchronized
    fun requeue(id: String): Boolean {
        val current = jobs[id] ?: return false
        if (id !in running || current.state != JobState.RUNNING) return false
        jobs[id] = current.copy(state = JobState.QUEUED)
        running -= id; exclusiveRunning -= id
        return true
    }

    /** Most client jobs that may wait at once; with the running slots this is what the queue can hold before it answers QueueFull. */
    val clientQueueCapacity: Int get() = limits.maximumQueued

    /** Engine-only lifecycle operations do not depend on a caller's read/cancel scopes. */
    /** True while the user has a queued job or a job still holding the inference slot (a cancelled job keeps it until its worker exits). */
    @Synchronized fun holdsWork(userId: String): Boolean = jobs.values.any { it.owner == userId && (it.id in running || it.state == JobState.QUEUED) }

    @Synchronized fun live(id: String): Boolean = jobs[id]?.state in setOf(JobState.QUEUED, JobState.RUNNING)
    @Synchronized fun expire(id: String): Job? {
        val job = jobs[id]?.takeIf { live(id) } ?: return null
        jobs[id] = job.copy(state = JobState.INTERRUPTED, finishedAt = clock())
        return job
    }

    @Synchronized
    fun owned(identity: Identity, id: String): Job? = jobs[id]?.takeIf {
        Access.mayAccess(identity, it.owner, "jobs:read")
    }

    @Synchronized
    fun list(identity: Identity): List<Job> = jobs.values.filter {
        Access.mayAccess(identity, it.owner, "jobs:read")
    }

    /** The job [userId] submitted, without the read scope: a submit route waits for the answer it asked for. */
    @Synchronized fun submitted(userId: String, id: String): Job? = jobs[id]?.takeIf { it.owner == userId }

    /** Internal lifecycle lookup; retention must not depend on a caller's read permission. */
    @Synchronized fun retains(id: String): Boolean = id in jobs

    @Synchronized fun adminList(actor: Identity, channel: Channel): List<Job> {
        check(Access.mayAdminister(actor, channel))
        val now = clock()
        return jobs.values.sortedWith(compareBy<Job> {
            if (it.id in running) 0 else if (it.state == JobState.QUEUED) { if (it.master) 1 else 2 } else 3
        }.thenBy { if (it.state == JobState.QUEUED && !it.master) -score(it, now) else 0 }
            .thenBy { if (it.state == JobState.QUEUED || it.id in running) it.sequence else -it.sequence })
    }
    fun priority(job: Job): Int = policy.priority(job.endpoint, job.client)

    /** Queue time of [job] in ms: a live job counts up to now, a finished job stops at its finish time. */
    @Synchronized fun elapsedMillis(job: Job): Long = ((job.finishedAt ?: clock()) - job.submittedAt).coerceAtLeast(0)

    /** Aging lets old client work overtake newer client work by at most maximumAgingBonus. */
    private fun score(job: Job, now: Long): Long = priority(job).toLong() + aging(job, now)
    private fun aging(job: Job, now: Long): Long = ((now - job.submittedAt).coerceAtLeast(0) / limits.agingMillis).coerceAtMost(limits.maximumAgingBonus.toLong())

    /** Aging bonus a queued client job has earned now (0 for the master, running and finished jobs): added to [priority] only for ordering. */
    @Synchronized fun agingBonus(job: Job): Long = if (job.state == JobState.QUEUED && !job.master) aging(job, clock()) else 0L

    private fun prune() {
        val removable = jobs.values.filter {
            it.id !in running && it.state !in setOf(JobState.QUEUED, JobState.RUNNING)
        }
        removable.take((jobs.size - limits.retainedJobs).coerceAtLeast(0))
            .forEach { jobs.remove(it.id) }
    }
}
