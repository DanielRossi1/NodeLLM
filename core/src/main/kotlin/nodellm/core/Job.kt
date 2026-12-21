package nodellm.core

enum class JobState { QUEUED, RUNNING, COMPLETED, FAILED, CANCELLED, INTERRUPTED }

data class Job(
    val id: String,
    val owner: String,
    val client: String,
    val endpoint: String,
    val submittedAt: Long,
    val sequence: Long,
    val state: JobState = JobState.QUEUED,
    val master: Boolean = false,
    /** Scheduler clock (ms) when the job reached a terminal state; null while it is queued, running or requeued. */
    val finishedAt: Long? = null
)

class QueueFull(message: String) : IllegalStateException(message)
