package nodellm.core

/** Tool-call format named by the markers of a chat template. */
enum class ToolCallFormat(val label: String) {
    QWEN_XML("qwen-xml"), MINICPM_XML("minicpm-xml"),
    /** Hermes-style JSON calls, as in Qwen3, SmolLM3 and Granite templates: <tool_call>{"name": ..., "arguments": {...}}</tool_call>. */
    HERMES_JSON("hermes-json"),
    /** Mixed or partial markers: the node cannot tell the format, so it stays generic. */
    AMBIGUOUS("ambiguous"),
    NONE("none")
}

data class TemplateEvidence(val format: ToolCallFormat, val thinkingSupported: Boolean)

/**
 * Feature-based reading of a chat template, used only when its SHA-256 is not pinned.
 * Every marker must be present in full; anything partial or mixed is AMBIGUOUS, never guessed.
 * Templates may keep the call instruction inside a Jinja string, so escaped quotes are read as plain quotes first.
 */
object ToolTemplateClassifier {
    /** A JSON call written as an explicit object: {"name": ..., "arguments": ...}. */
    private val explicitJsonCall = Regex("\\{\\s*\"name\"\\s*:[^}]*\"arguments\"\\s*:")
    /** Jinja filter `| string` (with or without spaces), used by templates that serialize tools without tojson. */
    private val stringFilter = Regex("\\|\\s*string\\b")

    fun classify(template: String): TemplateEvidence {
        val text = template.replace("\\\"", "\"")
        val qwen = "<tool_call>" in text && "<function=" in text && "<parameter=" in text
        val minicpm = "<function name=" in text && "<param name=" in text
        val xmlCalls = "<function=" in text || "<function name=" in text
        val serializesTools = "tojson" in text || stringFilter.containsMatchIn(text) || explicitJsonCall.containsMatchIn(text)
        val json = "<tool_call>" in text && "\"arguments\"" in text && serializesTools && !xmlCalls
        val format = when {
            qwen && minicpm -> ToolCallFormat.AMBIGUOUS
            qwen -> ToolCallFormat.QWEN_XML
            minicpm -> ToolCallFormat.MINICPM_XML
            json -> ToolCallFormat.HERMES_JSON
            "<tool_call>" in text || xmlCalls -> ToolCallFormat.AMBIGUOUS
            else -> ToolCallFormat.NONE
        }
        val thinking = "enable_thinking" in template || "<think>" in template
        return TemplateEvidence(format, thinking)
    }
}
