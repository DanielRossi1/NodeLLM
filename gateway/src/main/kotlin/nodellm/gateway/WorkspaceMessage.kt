package nodellm.gateway

import com.google.gson.Gson
import com.google.gson.JsonObject
import nodellm.core.RuntimeLimits
import java.util.UUID

/** Saved transcript row. Unknown keys are refused by name, so a new field must be added here and in the browser schema together. */
internal object WorkspaceMessage {
    val fields = setOf("type","text","complete","runId","jobId","jobState","imageJob","admissionId","admissionKind","toolRunId","reasoningPrefilled","toolReasoningPrefilled","outputStarted","contextWindow","timings","finishReason","createdAt","attachments","attachmentNotes","toolDetails","reasoning","reasoningTruncated","imageNote")
    private val types = setOf("user","assistant","error","tool")
    private val jobStates = setOf("QUEUED","RUNNING","COMPLETED","FAILED","CANCELLED","INTERRUPTED")
    private val timingKeys = setOf("prefillMs","decodeMs","reasoningTokens","reusedTokens","majorFaults","prefillMajorFaults","decodeMajorFaults","prefixSource","promptTokens","completionTokens","turns")
    private const val MAX_EPOCH = 253402300799999L

    fun validate(message: JsonObject) {
        FieldRules.keys(message, setOf("type", "text"), fields)
        val type = FieldRules.text(message, "type", 32)
        FieldRules.check(type in types, "type", "unknown message type")
        FieldRules.text(message, "text", 128_000)
        if (message.has("attachmentNotes")) validateNotes(message, type)
        if (message.has("reasoning")) {
            FieldRules.check(type in setOf("assistant", "error"), "reasoning", "only assistant or error messages carry reasoning")
            FieldRules.text(message, "reasoning", Int.MAX_VALUE)
            FieldRules.check(Gson().toJson(message.get("reasoning")).toByteArray().size <= 24_000, "reasoning", "larger than 24000 bytes")
        }
        if (message.has("reasoningTruncated")) {
            FieldRules.check(message.has("reasoning"), "reasoningTruncated", "requires reasoning")
            FieldRules.flag(message, "reasoningTruncated")
        }
        if (message.has("toolDetails")) {
            FieldRules.check(type == "tool", "toolDetails", "only tool messages carry tool details")
            WorkspaceToolDetails.validate(FieldRules.obj(message, "toolDetails"))
        }
        if (message.has("attachments")) validateAttachments(message, type)
        if (message.has("createdAt")) FieldRules.number(message, "createdAt", 1, MAX_EPOCH)
        // Marks a settled image run that left a stop or failure note instead of an image: the image evidence a chat kind reads.
        if (message.has("imageNote")) {
            FieldRules.check(type == "error", "imageNote", "only error messages carry the image note marker")
            FieldRules.check(FieldRules.flag(message, "imageNote"), "imageNote", "must be true when present")
        }
        if (message.has("toolReasoningPrefilled")) FieldRules.check(type in setOf("assistant", "error"), "toolReasoningPrefilled", "only assistant or error messages carry it")
        for (key in listOf("complete", "reasoningPrefilled", "toolReasoningPrefilled", "outputStarted")) if (message.has(key)) FieldRules.flag(message, key)
        for (key in listOf("runId", "toolRunId")) if (message.has(key)) uuid(message, key)
        if (message.has("admissionId") || message.has("admissionKind")) validateAdmission(message, type)
        if (message.has("jobId")) {
            FieldRules.check(type in setOf("assistant", "error") && !message.has("runId"), "jobId", "only a job answer carries a job id")
            val value = FieldRules.text(message, "jobId", 36)
            FieldRules.check(UUID.fromString(value).toString() == value.lowercase(), "jobId", "must be a canonical UUID")
        }
        if (message.has("jobState")) {
            FieldRules.check(message.has("jobId"), "jobState", "requires jobId")
            FieldRules.check(FieldRules.text(message, "jobState", 32) in jobStates, "jobState", "unknown job state")
        }
        // Marks a pending image answer whose job the chat follows on reopen: never a finished answer, never another row kind.
        if (message.has("imageJob")) {
            FieldRules.check(type == "assistant" && message.has("jobId") && !message.has("runId"), "imageJob", "only a pending job answer carries the image marker")
            FieldRules.check(FieldRules.flag(message, "imageJob"), "imageJob", "must be true when present")
            FieldRules.check(message.get("complete")?.asBoolean == false, "imageJob", "only a pending answer carries the image marker")
        }
        // Measured by the device for the answer (diagnostic); counts only, never text.
        if (message.has("timings")) {
            val timings = FieldRules.obj(message, "timings")
            timings.keySet().firstOrNull { it !in timingKeys }?.let { FieldRules.fail("timings.$it", "unknown counter") }
            timings.keySet().forEach { FieldRules.number(timings, it, 0, Int.MAX_VALUE.toLong(), "timings") }
        }
        if (message.has("finishReason")) FieldRules.check(FieldRules.text(message, "finishReason", 16) in setOf("STOP", "LENGTH", "CANCELLED", "REPETITION", "LOW_MEMORY"), "finishReason", "unknown finish reason")
        if (message.has("contextWindow")) validateWindow(FieldRules.obj(message, "contextWindow"))
    }

    private fun uuid(message: JsonObject, key: String) {
        UUID.fromString(FieldRules.text(message, key, 36))
    }

    private fun validateNotes(message: JsonObject, type: String) {
        FieldRules.check(type in setOf("user", "assistant"), "attachmentNotes", "only user or assistant messages carry attachment notes")
        FieldRules.rows(message, "attachmentNotes", 16).forEach { note ->
            FieldRules.keys(note, setOf("name", "bytes"), prefix = "attachmentNotes")
            FieldRules.check(FieldRules.text(note, "name", 128, "attachmentNotes").isNotEmpty(), "attachmentNotes.name", "must not be empty")
            FieldRules.number(note, "bytes", 1, Long.MAX_VALUE, "attachmentNotes")
        }
    }

    private fun validateAttachments(message: JsonObject, type: String) {
        FieldRules.check(type in setOf("user", "assistant"), "attachments", "only user or assistant messages carry attachments")
        val files = FieldRules.rows(message, "attachments", 8)
        FieldRules.check(files.size in 1..8, "attachments", "must have 1 to 8 files")
        val ids = files.map { file ->
            FieldRules.keys(file, setOf("id", "name", "bytes"), setOf("kind"), "attachments")
            if (file.has("kind")) FieldRules.check(FieldRules.text(file, "kind", 16, "attachments") in setOf("document", "image"), "attachments.kind", "must be document or image")
            val id = FieldRules.text(file, "id", 36, "attachments")
            runCatching { UUID.fromString(id) }.getOrElse { FieldRules.fail("attachments.id", "must be a UUID") }
            FieldRules.check(FieldRules.text(file, "name", 128, "attachments").isNotEmpty(), "attachments.name", "must be 1 to 128 characters")
            FieldRules.check(FieldRules.number(file, "bytes", 1, Long.MAX_VALUE, "attachments") > 0, "attachments.bytes", "must be positive")
            id
        }
        FieldRules.check(ids.distinct().size == ids.size, "attachments.id", "duplicate attachment")
    }

    private fun validateAdmission(message: JsonObject, type: String) {
        FieldRules.check(type in setOf("assistant", "error") && !message.has("jobId") && !message.has("runId"), "admissionId", "only a pending answer carries an admission")
        FieldRules.check(message.has("admissionId") && message.has("admissionKind"), "admissionKind", "admission id and kind must be saved together")
        val admission = FieldRules.text(message, "admissionId", 36)
        FieldRules.check(UUID.fromString(admission).toString() == admission, "admissionId", "must be a canonical UUID")
        FieldRules.check(FieldRules.text(message, "admissionKind", 12) in setOf("job", "conversation"), "admissionKind", "unknown admission kind")
        FieldRules.check(!FieldRules.flag(message, "complete"), "complete", "must be false while an admission is pending")
    }

    private fun validateWindow(window: JsonObject) {
        val required = setOf("contextSize", "promptTokensBefore", "promptTokensAfter", "reservedOutputTokens", "removedMessages", "removedTurns")
        val optional = setOf("transportRemovedMessages", "transportRemovedTurns", "shortenedMessages")
        FieldRules.keys(window, required, optional, "contextWindow")
        val counts = (required + optional).filter { window.has(it) }.associateWith { FieldRules.number(window, it, 0, Int.MAX_VALUE.toLong(), "contextWindow") }
        val context = counts.getValue("contextSize"); val reserved = counts.getValue("reservedOutputTokens")
        FieldRules.check(context in 128..RuntimeLimits.MAX_CONTEXT.toLong() && reserved in 1 until context, "contextWindow", "context or reserved output is out of range")
        FieldRules.check(counts.getValue("promptTokensAfter") <= context - reserved && counts.getValue("promptTokensBefore") >= counts.getValue("promptTokensAfter"), "contextWindow", "prompt token counts are inconsistent")
        FieldRules.check(counts.getValue("removedTurns") <= counts.getValue("removedMessages"), "contextWindow", "removed turns exceed removed messages")
    }
}
