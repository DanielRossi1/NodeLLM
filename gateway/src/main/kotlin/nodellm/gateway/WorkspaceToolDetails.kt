package nodellm.gateway

import com.google.gson.Gson
import com.google.gson.JsonObject

/**
 * Display-only archive schema for tool cards, written by web/tool-display.js and web/tool-change.js. Never consulted by the broker
 * or the model tool parser. Tool names are not listed here: they are free text, so new and legacy tools stay storable.
 */
internal object WorkspaceToolDetails {
    /** Limit of the whole card in the serialized form the browser sends; web/tool-display.js fits every card to the same budget. */
    const val MAX_BYTES = 56_000
    const val MAX_TEXT_BYTES = 32_768
    private val required = setOf("name", "arguments", "state", "approval", "startedAt")
    private val optional = setOf("endedAt", "output", "sources", "truncated", "failed", "stdout", "stderr", "change",
        "language", "source", "exception", "exitStatus", "timedOut", "bound", "approvalExpiresAt", "thumbnail", "imageIds")
    private val states = setOf("WAITING_INPUT", "WAITING_APPROVAL", "QUEUED", "RUNNING", "COMPLETED", "FAILED", "CANCELLED", "INTERRUPTED")
    private val approvals = setOf("PENDING", "AUTHORIZED", "UNRESOLVED")
    private val changeRequired = setOf("path", "version", "beforeSha", "afterSha", "diff", "diffTruncated")
    /** Move cards only: web/tool-change.js saves the source path and the replaced flag together. */
    private val changeMove = setOf("from", "replaced")
    /** Project paths reach the card as at most 160 UTF-16 units (web/tool-change.js); 1024 bytes covers that in UTF-8 with room. */
    const val PATH_MAX_BYTES = 1024
    private const val MAX_EPOCH = 253402300799999L

    fun validate(value: JsonObject) {
        FieldRules.keys(value, required, optional, "toolDetails")
        FieldRules.check(FieldRules.text(value, "name", 128, "toolDetails").isNotBlank(), "toolDetails.name", "must not be blank")
        FieldRules.check(FieldRules.text(value, "state", 32, "toolDetails") in states, "toolDetails.state", "unknown state")
        FieldRules.check(FieldRules.text(value, "approval", 32, "toolDetails") in approvals, "toolDetails.approval", "unknown approval")
        val args = FieldRules.obj(value, "arguments", "toolDetails")
        FieldRules.check(args.size() in 0..8, "toolDetails.arguments", "must have 0 to 8 entries")
        args.keySet().forEach { key ->
            FieldRules.check(key.length in 1..128, "toolDetails.arguments", "argument name must be 1 to 128 characters")
            FieldRules.bounded(args, key, MAX_TEXT_BYTES, "toolDetails.arguments")
        }
        FieldRules.check(args.entrySet().sumOf { it.value.asString.toByteArray().size } <= MAX_TEXT_BYTES, "toolDetails.arguments", "larger than $MAX_TEXT_BYTES bytes")
        val start = FieldRules.number(value, "startedAt", 1, MAX_EPOCH, "toolDetails")
        if (value.has("endedAt")) FieldRules.check(FieldRules.number(value, "endedAt", 1, MAX_EPOCH, "toolDetails") >= start, "toolDetails.endedAt", "earlier than startedAt")
        if (value.has("truncated")) FieldRules.flag(value, "truncated", "toolDetails")
        if (value.has("failed")) FieldRules.flag(value, "failed", "toolDetails")
        if (value.has("output")) FieldRules.bounded(value, "output", MAX_TEXT_BYTES, "toolDetails")
        for (key in listOf("stdout", "stderr")) if (value.has(key)) FieldRules.bounded(value, key, MAX_TEXT_BYTES, "toolDetails")
        // Code-run card fields: the language, the source (file or inline), the exit status and the exception line.
        if (value.has("language")) FieldRules.bounded(value, "language", 32, "toolDetails")
        if (value.has("source")) FieldRules.bounded(value, "source", 1024, "toolDetails")
        if (value.has("exception")) FieldRules.bounded(value, "exception", 2048, "toolDetails")
        if (value.has("exitStatus")) FieldRules.number(value, "exitStatus", 0, 255, "toolDetails")
        if (value.has("timedOut")) FieldRules.flag(value, "timedOut", "toolDetails")
        // Epoch milliseconds when a call waiting for the phone master stops waiting (the approval window).
        if (value.has("approvalExpiresAt")) FieldRules.number(value, "approvalExpiresAt", 1, MAX_EPOCH, "toolDetails")
        // Browser card: a small JPEG preview made for the user; it is never sent to the model.
        if (value.has("thumbnail")) FieldRules.check(FieldRules.bounded(value, "thumbnail", 24_000, "toolDetails").startsWith("data:image/jpeg;base64,"), "toolDetails.thumbnail", "must be a JPEG data URL")
        // Pictures a tool produced: attachment IDs in the owner's store, shown as thumbnails by the existing attachment preview.
        if (value.has("imageIds")) {
            val ids = value.get("imageIds")
            FieldRules.check(ids.isJsonArray && ids.asJsonArray.size() in 1..ToolImage.MAXIMUM_PER_RESULT && ids.asJsonArray.all { id ->
                id.isJsonPrimitive && id.asJsonPrimitive.isString && runCatching { java.util.UUID.fromString(id.asString) }.isSuccess }, "toolDetails.imageIds", "must be 1 to ${ToolImage.MAXIMUM_PER_RESULT} attachment IDs")
        }
        if (value.has("bound")) validateBound(FieldRules.obj(value, "bound", "toolDetails"))
        if (value.has("change")) validateChange(FieldRules.obj(value, "change", "toolDetails"))
        if (value.has("sources")) validateSources(value)
        FieldRules.check(Gson().toJson(value).toByteArray().size <= MAX_BYTES, "toolDetails", "larger than $MAX_BYTES bytes")
    }

    /**
     * Server-bound arguments (project, chat) that the run event reports for Undo and the card: a map from the argument name to its
     * verified id. Empty when a tool binds nothing; the browser sends `{}` in that case.
     */
    private fun validateBound(bound: JsonObject) {
        FieldRules.check(bound.size() in 0..8, "toolDetails.bound", "must have 0 to 8 entries")
        bound.keySet().forEach { key ->
            FieldRules.check(key.length in 1..64, "toolDetails.bound", "key must be 1 to 64 characters")
            FieldRules.bounded(bound, key, 256, "toolDetails.bound")
        }
    }

    /** File-change card data from web/tool-change.js: every key is always present, and the values may be null. */
    private fun validateChange(change: JsonObject) {
        FieldRules.keys(change, changeRequired, changeMove, prefix = "toolDetails.change")
        FieldRules.bounded(change, "path", PATH_MAX_BYTES, "toolDetails.change")
        FieldRules.nullableNumber(change, "version", 0, 9007199254740991L, "toolDetails.change")
        FieldRules.nullableBounded(change, "beforeSha", 80, "toolDetails.change")
        FieldRules.nullableBounded(change, "afterSha", 80, "toolDetails.change")
        FieldRules.nullableBounded(change, "diff", MAX_TEXT_BYTES, "toolDetails.change")
        FieldRules.flag(change, "diffTruncated", "toolDetails.change")
        FieldRules.check(change.has("from") == change.has("replaced"), "toolDetails.change", "from and replaced are saved together")
        if (change.has("from")) {
            FieldRules.bounded(change, "from", PATH_MAX_BYTES, "toolDetails.change")
            FieldRules.flag(change, "replaced", "toolDetails.change")
        }
    }

    private fun validateSources(value: JsonObject) {
        val sources = FieldRules.rows(value, "sources", 16, "toolDetails")
        sources.forEach { row ->
            FieldRules.keys(row, setOf("title", "url"), prefix = "toolDetails.sources")
            FieldRules.bounded(row, "title", 1024, "toolDetails.sources")
            FieldRules.bounded(row, "url", 4096, "toolDetails.sources")
        }
    }
}
