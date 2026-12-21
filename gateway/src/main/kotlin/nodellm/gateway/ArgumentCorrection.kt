package nodellm.gateway

import nodellm.core.ModelTool
import nodellm.core.ToolCall

/** Missing fields can be explained once before any execution; unknown fields remain a hard rejection. */
internal object ArgumentCorrection {
    fun message(schema: ModelTool,call: ToolCall, example: String? = null): String {
        require(call.arguments.keys.all { key -> schema.arguments.any { it.first==key } }) { "Invalid tool arguments" }
        val required=schema.arguments.filterNot { it.first in schema.optional }
        val missing=missing(schema, call)
        // Every required field is present but a value is not of its type: the normal correction, naming the values, not a failed run.
        if (missing.isEmpty()) {
            val mistyped = call.arguments.filter { (key, value) -> schema.typeOf(key).coerce(value) == null }.keys
            return invalid(call, "the value of ${mistyped.joinToString().ifEmpty { "an argument" }} does not match its type", example)
        }
        return ModelJson.write(mapOf("tool" to call.name,"callId" to call.id,"failed" to true,
            "output" to "No tool was executed. Missing required string fields: ${missing.joinToString { it.first }}. " +
                "Make one complete call with all required fields. ${required.joinToString { "${it.first}: ${it.second}" }}" + withExample(example),
            "contentTrusted" to false))
    }
    /** Required fields the call does not name; empty when every required field is present (a value may still be mistyped). */
    fun missing(schema: ModelTool, call: ToolCall): List<Pair<String, String>> =
        schema.arguments.filterNot { it.first in schema.optional }.filterNot { it.first in call.arguments }
    /** A value the tool rejected before running (e.g. an unknown id): the model may fix it; nothing was executed. */
    fun invalid(call: ToolCall, reason: String, example: String? = null): String = ModelJson.write(mapOf("tool" to call.name, "callId" to call.id, "failed" to true,
        "output" to "No tool was executed: ${reason.take(300)}. Fix the arguments or use another tool; do not repeat the same call." + withExample(example), "contentTrusted" to false))
    /** A tool name the request does not offer: nothing ran; the result lists what is available. */
    fun unknown(call: ToolCall, available: List<String>): String = ModelJson.write(mapOf("tool" to call.name.take(64), "callId" to call.id, "failed" to true,
        "output" to "No tool was executed: ${call.name.take(64)} is not available here. Available tools: ${available.joinToString(", ").ifEmpty { "none" }}. " +
            (if (McpCallTool.NAME in available) "A phone tool such as ${call.name.take(64)} is called through ${McpCallTool.NAME}: {\"name\":\"${McpCallTool.NAME}\",\"arguments\":{\"server\":\"builtin\",\"tool\":\"${call.name.take(64)}\"}}. " else "") +
            "Use one of them, or answer directly and say what the user can do.", "contentTrusted" to false))
    /** Call markup the parser refused (unclosed, nested, too many calls): nothing ran; one complete call is expected. */
    fun malformed(reason: String, toolsOpen: Boolean, example: String? = null): String = ModelJson.write(mapOf("tool" to "invalid_tool_call", "failed" to true,
        "output" to "No tool was executed: ${reason.take(200)}. " + if (toolsOpen) "Write each call complete, in the exact format of the instructions, at most four calls, or answer in plain text." + withExample(example)
            else "No more tools are available: answer now in plain text with the results already obtained.", "contentTrusted" to false))
    /** A correct call shown after a refusal, so the retry copies a valid shape; absent when the tool has no example. */
    private fun withExample(example: String?): String = example?.let { " $it" } ?: ""
    /** The same call with the same arguments again: its earlier result is in the conversation; nothing ran twice. */
    fun repeated(call: ToolCall): String = ModelJson.write(mapOf("tool" to call.name.take(64), "callId" to call.id, "failed" to true,
        "output" to "Not executed again: this exact call was already made and its result is above. Use that result, try a call with different arguments, or answer now and say what is still missing.", "contentTrusted" to false))
}
