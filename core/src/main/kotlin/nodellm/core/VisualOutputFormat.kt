package nodellm.core

/** Chosen by the live conversation's existing format correction; never decoded from public request JSON. */
enum class VisualOutputFormat(val nativeCode: Int, val kind: String) {
    NONE(0, ""), CHART(1, "chart"), DIAGRAM(2, "diagram");

    val instruction: String get() = when (this) {
        NONE -> ""
        CHART -> "The existing format correction requires one fenced chart JSON object, keys in this order: " +
            "type (bar/line/pie), title, x (labels), series (objects with name then values), unit. " +
            "Use supplied labels, values and literal units; null only for genuinely missing values. No prose outside the block."
        DIAGRAM -> "The existing format correction requires one fenced diagram JSON object, keys in this order: " +
            "title, direction (TB/LR), nodes (objects with id, label, shape box/round/diamond), " +
            "edges (objects with from, to, label; empty label allowed). Connect existing unique ids only. No prose outside the block."
    }
    companion object {
        fun forRequest(request: String) = when (VisualFormatting.kind(request)) {
            "chart" -> CHART; "diagram" -> DIAGRAM; else -> NONE
        }
    }
}

/** Safe public diagnostic; native details and arbitrary exception text are never exposed. */
class StructuredOutputFailure : IllegalStateException("The model could not complete the required visual format. No unconstrained retry was made.")
