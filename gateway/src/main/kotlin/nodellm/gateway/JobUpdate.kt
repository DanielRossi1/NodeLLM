package nodellm.gateway

import nodellm.core.GenerationOutcome
import nodellm.core.JobState

data class JobUpdate(val state: JobState, val text: String, val nextOffset: Int,
                     val error: String?, val outcome: GenerationOutcome?) {
    val terminal get() = state !in setOf(JobState.QUEUED, JobState.RUNNING)
}
