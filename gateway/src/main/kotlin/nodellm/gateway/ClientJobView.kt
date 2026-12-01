package nodellm.gateway

import nodellm.core.Job
import nodellm.core.JobState

/** Fields a client may see about its own job. The global scheduler sequence and internal owner/client IDs stay private. */
internal data class ClientJobView(val id: String, val endpoint: String, val state: JobState, val submittedAt: Long) {
    companion object {
        fun of(job: Job) = ClientJobView(job.id, job.endpoint, job.state, job.submittedAt)
    }
}
