package nodellm.gateway

import nodellm.core.ToolCall
import nodellm.core.ToolProtocols

/** A recovered live question must precede its tool result in the model's actual protocol, just like a native call. */
internal object QuestionTranscript {
    fun render(protocol: String?, call: ToolCall): String? = runCatching {
        require(call.name == UserQuestion.NAME)
        UserQuestion.validate(call.arguments)
        val text = when (protocol) {
            ToolProtocols.MINICPM_XML -> "<function name=\"${call.name}\">" + call.arguments.entries.joinToString("") {
                "<param name=\"${it.key}\">${xml(it.value)}</param>"
            } + "</function>"
            ToolProtocols.HERMES_JSON -> "<tool_call>\n" + ModelJson.write(mapOf("name" to call.name, "arguments" to call.arguments)) + "\n</tool_call>"
            ToolProtocols.QWEN_XML, ToolProtocols.GENERIC -> "<tool_call>\n<function=${call.name}>\n" +
                call.arguments.entries.joinToString("\n") { "<parameter=${it.key}>\n${it.value}\n</parameter>" } +
                "\n</function>\n</tool_call>"
            else -> return null
        }
        // Unsupported delimiter content stays original prose; never silently change arguments or create another call.
        val parsed = ToolCallParsers.parse(protocol, text).calls.single()
        require(parsed.name == call.name && parsed.arguments == call.arguments)
        text
    }.getOrNull()
    private fun xml(text: String) = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
}
