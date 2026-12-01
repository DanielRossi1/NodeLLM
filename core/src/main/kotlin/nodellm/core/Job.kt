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
    val master: Boolean = false
)

class QueueFull(message: String) : IllegalStateException(message)
