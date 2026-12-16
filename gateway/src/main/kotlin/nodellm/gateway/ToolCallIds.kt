package nodellm.gateway

import java.util.UUID

/**
 * The one source of tool-call ids created while parsing a model turn. An id is a name-based UUID of the turn scope and the
 * call's ordinal in that parse, so parsing the same text in the same scope gives the same ids, and ids stay unique within a
 * conversation when the scope names the run and its step. The shape is a standard UUID, so persisted records keep validating
 * it, and ids written before this change (random UUIDs) are still accepted as they are.
 */
internal class ToolCallIds(private val scope: String) {
    private var ordinal = 0

    fun next(): String = UUID.nameUUIDFromBytes("$scope#call-${ordinal++}".toByteArray(Charsets.UTF_8)).toString()

    companion object {
        /** The scope of one model turn: the run and its step, which is unique within a conversation. */
        fun turn(runId: String, step: Int): String = "$runId/$step"
    }
}
