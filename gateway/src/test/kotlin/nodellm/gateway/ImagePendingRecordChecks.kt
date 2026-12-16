package nodellm.gateway

import com.google.gson.JsonObject

private const val JOB = "3f2b8a64-5c1d-4e7a-9b20-6d8f1a2c3e4f"

private fun row(vararg fields: Pair<String, Any>) = JsonObject().apply {
    fields.forEach { (key, value) -> if (value is Boolean) addProperty(key, value) else addProperty(key, value.toString()) }
}

private fun accepted(message: JsonObject) = runCatching { WorkspaceMessage.validate(message) }.isSuccess

/** A pending image answer is saved with its job id and the imageJob marker; the marker is refused anywhere else. */
fun main() {
    val pending = row("type" to "assistant", "text" to "Generating image…", "complete" to false, "jobId" to JOB, "imageJob" to true)
    check(accepted(pending)) { "a pending image placeholder with its job id must validate" }
    check(!accepted(row("type" to "assistant", "text" to "x", "complete" to false, "imageJob" to true))) { "imageJob without jobId must be refused" }
    check(!accepted(row("type" to "assistant", "text" to "x", "complete" to true, "jobId" to JOB, "imageJob" to true))) { "a finished answer cannot carry imageJob" }
    check(!accepted(row("type" to "user", "text" to "x", "complete" to false, "imageJob" to true))) { "a user row cannot carry imageJob" }
    check(!accepted(row("type" to "assistant", "text" to "x", "complete" to false, "jobId" to JOB, "imageJob" to false))) { "imageJob must be true when present" }
    check(!accepted(row("type" to "assistant", "text" to "x", "complete" to false, "jobId" to JOB, "runId" to "3f2b8a64-5c1d-4e7a-9b20-6d8f1a2c3e50", "imageJob" to true))) { "a run answer cannot carry imageJob" }
    // Export strips live job identifiers; the marker must go with them, or the exported row would not validate.
    val exported = HistoryFormat.inert(pending)
    check(!exported.has("imageJob") && !exported.has("jobId")) { "export removes the job marker and id" }
    check(accepted(exported)) { "an exported pending image row validates" }
    println("Image pending record checks passed: marker accepted only on a pending image answer with its job, stripped by export")
}
