package nodellm.gateway

import nodellm.core.ToolCall

/**
 * Destructive project changes: a delete, a move away from a path, or an overwrite. A path gets at most one per model turn;
 * a later destructive call on that path is skipped, so the model reads the result before it changes the path again.
 */
internal class ConversationBatch {
    private val changed = mutableSetOf<String>()
    fun begin() = changed.clear()

    /** The path of [call] that this turn has already changed destructively, or null when the call may run. */
    fun blockedBy(call: ToolCall): String? {
        val paths = when (call.name) {
            ProjectDeleteTool.NAME -> listOfNotNull(call.arguments["path"])
            ProjectMoveTool.NAME -> listOfNotNull(call.arguments["path"], call.arguments["to"])
            else -> emptyList()
        }
        return paths.firstOrNull { it in changed }
    }

    /** Records a successful call: a delete or move removes its source, a move or write that replaces text marks its target. */
    fun settled(call: ToolCall, metadata: Map<String, Any?>) {
        when (call.name) {
            ProjectDeleteTool.NAME -> call.arguments["path"]?.let(changed::add)
            ProjectMoveTool.NAME -> {
                call.arguments["path"]?.let(changed::add)
                if (metadata["replaced"] == true) call.arguments["to"]?.let(changed::add)
            }
            ProjectWriteTool.NAME -> if (metadata["created"] == false) call.arguments["path"]?.let(changed::add)
        }
    }
}

/** Approval of one call. Deleting a file the user owns always asks, whatever the profile's mode: the call's approval mode is
 *  forced to "ask", which uses the same approval flow as the profile's ask mode. Files the run created need no prompt.
 *  Moves keep the profile's mode: an identical target lets a move remove its source losslessly, by design. */
internal object DestructiveCalls {
    fun approvalMode(call: ToolCall, created: Set<String>, profileMode: String): String {
        val path = call.arguments["path"] ?: return profileMode
        return if (call.name == ProjectDeleteTool.NAME && path !in created) "ask" else profileMode
    }
}
