package nodellm.gateway

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import nodellm.core.ToolCall

/**
 * Parses Hermes-style JSON calls (Qwen3 and Granite-style templates): optional short prose, then `<tool_call>` blocks, one or
 * more per turn. A block holds one object or an array of such objects, and its `</tool_call>` may be missing: each `<tool_call>`
 * starts a segment, judged alone, which is a call once its JSON is complete. Each block is strict JSON with text, number or
 * boolean argument values; nothing but blanks may follow the JSON, and a raw control character inside a JSON string is refused, as is a repeated member name (the Qwen XML parser refuses a repeated parameter too).
 */
object HermesJsonToolParser {
    private const val OPEN = "<tool_call>"
    private const val CLOSE = "</tool_call>"
    private const val MAXIMUM_BLOCK = 16_384
    private val opening = Regex(OPEN)
    private const val MAXIMUM_DEPTH = 4
    private const val MAXIMUM_HEALED_CLOSERS = 2
    private val toolName = Regex("[a-z][a-z0-9_.]{0,63}")
    private val argumentName = Regex("[a-z][a-z0-9_]{0,63}")

    fun parse(output: String, prefilled: Boolean = false, scope: String = ""): ModelTurn {
        val ids = ToolCallIds(scope)
        if (output.toByteArray().size > 131_072) throw ToolProtocolError("Tool response too large")
        val (text, reasoning) = ToolTurnText.split(output, prefilled)
        val start = text.indexOf(OPEN)
        if (start < 0) return ModelTurn(text, emptyList(), reasoning)
        val outcome = ToolCallSegments.judge(text, start, opening.findAll(text, start + 1).map { it.range.first }.toList(),
            cutMayNest = { cutInsideString(it) }, parse = { segment, insideFence -> parseSegment(segment, insideFence, ids) })
        if (outcome.calls.isEmpty()) throw outcome.refusals.first()
        return ModelTurn(outcome.visibleText(ToolCallLayout.prose(text.substring(0, start))), outcome.calls, reasoning,
            refusals = outcome.refusals.map { it.clientMessage })
    }

    /**
     * One segment: the opening tag, one JSON object or array (or a value that is refused as not an object), an optional closing tag,
     * then blanks, fence markers or prose. Prose after the closing tag is kept only when that tag is explicit.
     */
    private fun parseSegment(segment: String, insideFence: Boolean, ids: ToolCallIds): SegmentResult {
        val body = segment.removePrefix(OPEN)
        val lead = body.indexOfFirst { !it.isWhitespace() }.let { if (it < 0) body.length else it }
        var healed = ""
        val end = if (body.getOrNull(lead) == '{' || body.getOrNull(lead) == '[') {
            JsonExtent.of(body, lead).end.takeIf { it >= 0 } ?: run {
                healed = missingClosers(body, lead)
                body.indexOf(CLOSE, lead)
            }
        } else body.indexOf(CLOSE).let { if (it < 0) body.length else it }
        val rest = body.substring(end).trimStart()
        val prose = ToolCallSegments.proseAfter(rest.removePrefix(CLOSE), closed = rest.startsWith(CLOSE), insideFence = insideFence)
        return SegmentResult(block(body.substring(lead, end) + healed, ids), prose)
    }

    /**
     * The brackets a call lacks when its explicit closing tag arrives with the JSON still open: small models often drop the last
     * `}` of a nested call. Only one or two missing brackets, outside any string, before an explicit `</tool_call>` are added;
     * anything else is a truncated call and is refused. Strict parsing still judges the repaired text.
     */
    private fun missingClosers(body: String, lead: Int): String {
        val truncated = ToolProtocolError("Invalid or truncated JSON tool call", "JSON object or array is not closed")
        val close = body.indexOf(CLOSE, lead).takeIf { it >= 0 } ?: throw truncated
        val extent = JsonExtent.of(body.substring(0, close), lead)
        if (extent.inString || extent.closers.length !in 1..MAXIMUM_HEALED_CLOSERS) throw truncated
        ToolCallDiagnostics.sink("Tool call healed: protocol=hermes-json-v1 appended=${extent.closers}")
        return extent.closers
    }

    /** A cut inside a JSON string may hide a nested call, so the whole turn is refused rather than running the piece after the cut. */
    private fun cutInsideString(segment: String): Boolean {
        val body = segment.removePrefix(OPEN).trimStart()
        return (body.startsWith("{") || body.startsWith("[")) && JsonExtent.of(body, 0).let { it.end < 0 && it.inString }
    }

    private fun block(raw: String, ids: ToolCallIds): List<ToolCall> {
        if (raw.length > MAXIMUM_BLOCK) throw ToolProtocolError("Tool call too large")
        val body = raw.trim()
        rejectRawControls(body)
        val root = try { StrictJson.parse(body, MAXIMUM_DEPTH, rejectDuplicateNames = true) } catch (_: RuntimeException) { throw ToolProtocolError("Invalid JSON tool call") }
        return when (root) {
            is JsonObject -> listOf(call(root, ids))
            is JsonArray -> root.map { item -> call(item as? JsonObject ?: throw ToolProtocolError("Each call must be a JSON object"), ids) }
            else -> throw ToolProtocolError("A tool call must be a JSON object")
        }.also { if (it.isEmpty()) throw ToolProtocolError("A tool call must name a tool") }
    }

    private fun call(raw: JsonObject, ids: ToolCallIds): ToolCall {
        val json = flattenedMcpCall(raw)
        if (json.keySet() != setOf("name", "arguments")) throw ToolProtocolError("A tool call needs exactly name and arguments")
        val tool = json.get("name").asPrimitiveString() ?: throw ToolProtocolError("Tool name must be text")
        if (!toolName.matches(tool)) throw ToolProtocolError("Invalid tool name")
        val arguments = json.get("arguments") as? JsonObject ?: throw ToolProtocolError("Arguments must be a JSON object")
        if (arguments.size() > 4) throw ToolProtocolError("At most four arguments are allowed") // an empty object is a valid call of a tool without arguments
        val values = arguments.entrySet().associate { (key, value) ->
            if (!argumentName.matches(key)) throw ToolProtocolError("Invalid argument name")
            key to (value.asPrimitiveString() ?: nestedArguments(tool, key, value) ?: throw ToolProtocolError("Argument values must be text, numbers or booleans"))
        }
        return ToolCall(ids.next(), tool, values)
    }

    /**
     * A 2B model sometimes writes mcp.call's own fields beside the name ({"name":"mcp.call","server":"builtin","tool":"network_status"}):
     * the intent is unambiguous, so they are read as its arguments. Only mcp.call, only server, tool and arguments, and only when
     * `arguments` does not already hold them; anything else is refused as before.
     */
    private fun flattenedMcpCall(json: JsonObject): JsonObject {
        val extras = setOf("server", "tool")
        if (json.get("name")?.asPrimitiveString() != McpCallTool.NAME || json.keySet().none { it in extras } || !json.keySet().all { it == "name" || it == "arguments" || it in extras }) return json
        val inner = when (val value = json.get("arguments")) { null -> JsonObject(); is JsonObject -> value.deepCopy(); else -> return json }
        extras.filter { json.has(it) }.forEach { if (!inner.has(it)) inner.add(it, json.get(it)) }
        return JsonObject().apply { add("name", json.get("name")); add("arguments", inner) }
    }

    /**
     * The one object value a call may carry: mcp.call's `arguments`, which the prompt shows as a JSON object and the tool takes as
     * its JSON text. Every other tool keeps primitive values only.
     */
    private fun nestedArguments(tool: String, key: String, value: JsonElement): String? =
        if (tool == McpCallTool.NAME && key == "arguments" && value is JsonObject) value.toString() else null

    /** Text, number or boolean only: the literal text of the value, never an object, array or null. */
    private fun JsonElement.asPrimitiveString(): String? = (this as? JsonPrimitive)?.asString

    /** A raw control character inside a JSON string is not strict JSON, although the Gson reader accepts it. */
    private fun rejectRawControls(body: String) {
        var inString = false; var escaped = false
        for (char in body) {
            when {
                escaped -> escaped = false
                inString && char == '\\' -> escaped = true
                char == '"' -> inString = !inString
                inString && char < ' ' -> throw ToolProtocolError("Control character inside a JSON string")
            }
        }
    }
}
