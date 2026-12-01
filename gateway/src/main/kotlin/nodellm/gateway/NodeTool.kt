package nodellm.gateway

import nodellm.core.Identity
import nodellm.core.ModelTool

/**
 * A tool the node runs itself (outside the platform sandbox): its model schema, validation and execution.
 * The master policy decides every call; [readOnly] tools have no effect outside the conversation, so the
 * profile's "ask before each tool" does not prompt for them. [bound] arguments are filled by the server from
 * the request (project, chat) and never chosen by the model.
 */
interface NodeTool {
    val definition: ToolDefinition
    val schema: ModelTool
    val readOnly: Boolean
    val bound: Set<String> get() = emptySet()
    fun validate(arguments: Map<String, String>)
    fun execute(identity: Identity, arguments: Map<String, String>, cancelled: () -> Boolean): ToolExecution
}
