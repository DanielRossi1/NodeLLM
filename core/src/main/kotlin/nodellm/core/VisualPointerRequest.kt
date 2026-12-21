package nodellm.core

private val NON_LETTERS = Regex("[^\\p{L}]+")

/**
 * Whether the system prompt carries [VisualFormatting.POINTER]: a chart or diagram tool is offered this turn, or the latest user
 * turn names a chart, graph, plot, diagram or schema form (English or Italian). Only that turn counts: an earlier request must not
 * change the system message of later turns, or every later turn loses the prefix saved for the plain chat (the native cache
 * restores a saved prefix only at its exact length). Assistant text never counts. Whole lowercase words, like [ProjectDeleteRequest];
 * the pointer is about 430 characters, so a default chat omits it.
 */
object VisualPointerRequest {
    /** The built-in visual tools; the pointer names them when offered. */
    val TOOLS: Set<String> = setOf("chart.create", "diagram.create")
    private val WORDS = setOf(
        "chart", "charts", "graph", "graphs", "plot", "plots", "diagram", "diagrams", "flowchart", "flowcharts", "schema", "schemas",
        "grafico", "grafici", "diagramma", "diagrammi", "istogramma", "istogrammi", "schemi",
    )

    fun needed(messages: List<ChatMessage>, offeredTools: Set<String>): Boolean =
        offeredTools.any { it in TOOLS } || messages.getOrNull(ToolImageCarrier.latestRequestIndex(messages))?.let { mentions(it.content) } == true

    private fun mentions(text: String): Boolean = text.lowercase().split(NON_LETTERS).any { it in WORDS }
}
