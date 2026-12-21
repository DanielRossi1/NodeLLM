package nodellm.gateway

/**
 * [output] is the full result: the card in the UI and the record read it. [modelOutput], when set, is the shorter text the model
 * reads in the next step; it is fixed at creation, so a result never changes its rendering later in the run.
 */
data class ToolExecution(val output: String, val failed: Boolean = false,
                         val sources: List<Map<String, String>> = emptyList(), val metadata: Map<String, Any> = emptyMap(),
                         val modelOutput: String? = null,
                         /** Pictures the tool produced. Never serialized: the conversation step stores them for the caller and publishes their IDs. */
                         @Transient val images: List<ToolImage> = emptyList()) {
    /** The text placed in the model-facing tool message: the compact form when there is one, always within the result limit. */
    fun forModel(): String = ToolText.headAndTail(modelOutput ?: output)
    /** The model-facing text within [limit] characters, cut or re-paged for [tool] (see [ToolTruncation]). */
    fun forModel(tool: String, limit: Int): String = ToolTruncation.modelText(tool, modelOutput ?: output, limit)
}
data class ToolDefinition(val id: String, val label: String, val ready: Boolean, val reason: String)
interface ToolExecutor {
    fun definitions(): List<ToolDefinition>
    fun execute(tool: String, arguments: Map<String, String>, cancelled: () -> Boolean): ToolExecution
}
class ToolDenied : RuntimeException("The master denied this tool.")
class ToolUnavailable(message: String) : RuntimeException(message), ClientSafeFailure {
    override val clientMessage: String get() = message ?: "Tool unavailable."
}
