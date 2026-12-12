package nodellm.gateway

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import nodellm.core.ArgumentType
import nodellm.core.Identity
import nodellm.core.ModelTool
import nodellm.core.QueueFull

/**
 * Built-in MCP server facade over the same policy-checked broker the model uses. Stateless Streamable-HTTP style:
 * one JSON-RPC message per POST, no session storage. Only tools the master policy allows (ALLOW) and that need no
 * project/chat binding are listed or callable here; approvals stay in the phone app's tool lane.
 */
class McpServerRoutes(private val broker: ToolBroker?) {
    fun handle(identity: Identity, method: String, path: String, type: String?, body: ByteArray): Reply? {
        if (path != PATH) return null
        if ("inference:submit" !in identity.scopes) return Reply.error(403, "SCOPE_REQUIRED", "The key cannot use tools.")
        if (method != "POST") return rpc(null, -32600, "POST this JSON-RPC endpoint; sessions are stateless.")
        if (type?.substringBefore(';') != "application/json") return Reply.error(415, "JSON_REQUIRED", "JSON is required.")
        if (body.size > 65_536) return rpc(null, -32600, "Request exceeds the 64 KiB limit.")
        val request = try { JsonParser.parseString(body.decodeToString()) } catch (_: RuntimeException) { return rpc(null, -32700, "Parse error") }
        if (!request.isJsonObject) return rpc(null, -32600, "Expected one JSON-RPC object")
        val call = request.asJsonObject
        val id: JsonElement? = call.get("id")?.takeUnless { it == com.google.gson.JsonNull.INSTANCE }
        val rpcMethod = call.get("method")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
            ?: return if (id == null) Reply(202, "") else rpc(id, -32600, "Missing method")
        if (id == null) return Reply(202, "") // notifications, including notifications/initialized
        val tools = broker ?: return rpc(id, -32000, "Tools are unavailable on this runtime.")
        return try {
            when (rpcMethod) {
                "initialize" -> result(id, initialize(call.params()))
                "ping" -> result(id, JsonObject())
                "tools/list" -> result(id, JsonObject().apply { add("tools", toolList(identity, tools)) })
                "tools/call" -> result(id, toolCall(identity, tools, call.params()))
                "resources/list" -> result(id, JsonObject().apply { add("resources", McpCatalog.resources()) })
                "resources/read" -> result(id, McpCatalog.read(identity, tools, call.params().get("uri")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString ?: throw RpcFailure(-32602, "resources/read needs a uri")))
                "prompts/list" -> result(id, JsonObject().apply { add("prompts", McpCatalog.prompts()) })
                "prompts/get" -> result(id, McpCatalog.prompt(call.params().get("name")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString ?: throw RpcFailure(-32602, "prompts/get needs a name")))
                else -> rpc(id, -32601, "Method not found: $rpcMethod")
            }
        } catch (error: RpcFailure) { rpc(id, error.code, error.message ?: "Invalid params") }
          catch (error: ToolDenied) { rpc(id, -32602, error.message ?: "Tool denied by policy") }
          catch (error: ToolUnavailable) { rpc(id, -32602, error.message ?: "Tool unavailable") }
          catch (error: QueueFull) { rpc(id, -32000, "Tool queue full") }
          catch (error: IllegalArgumentException) { rpc(id, -32602, error.message ?: "Invalid params") }
    }

    private fun initialize(params: JsonObject): JsonObject {
        val requested = params.get("protocolVersion")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString?.takeIf { it in SUPPORTED_PROTOCOLS }
        return JsonObject().apply { addProperty("protocolVersion", requested ?: PROTOCOL); add("capabilities", JsonObject().apply { add("tools", JsonObject().apply { addProperty("listChanged", false) }) }); add("serverInfo", JsonObject().apply { addProperty("name", "NodeLLM"); addProperty("version", "0.1") }) }
    }

    private fun toolList(identity: Identity, tools: ToolBroker): JsonArray {
        val array = JsonArray()
        for (definition in tools.definitions(identity)) {
            val id = definition["id"] as String
            if (definition["available"] != true || definition["policy"] != "ALLOW" || id == UserQuestion.NAME || tools.bound(id).isNotEmpty()) continue
            val schema = runCatching { ModelToolCatalog.select(tools, identity, listOf(id)).single() }.getOrNull() ?: continue
            array.add(JsonObject().apply {
                addProperty("name", id); addProperty("description", schema.description); add("inputSchema", inputSchema(schema))
            })
        }
        return array
    }

    private fun toolCall(identity: Identity, tools: ToolBroker, params: JsonObject): JsonObject {
        val name = params.get("name")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
            ?: throw RpcFailure(-32602, "tools/call needs a tool name")
        val definition = tools.definitions(identity).singleOrNull { it["id"] == name }
            ?: throw RpcFailure(-32602, "Unknown tool: $name")
        if (name == UserQuestion.NAME) throw RpcFailure(-32602, "Tool $name is interactive in a NodeLLM chat and is not exposed over MCP")
        if (tools.bound(name).isNotEmpty()) throw RpcFailure(-32602, "Tool $name needs a project or chat binding and is not exposed over MCP")
        if (definition["available"] != true || definition["policy"] != "ALLOW")
            throw RpcFailure(-32602, "Tool $name is not ALLOWed by the master policy for MCP calls")
        val argsObject = params.get("arguments")?.takeIf { it.isJsonObject }?.asJsonObject ?: JsonObject()
        val arguments = argsObject.entrySet().associate { (key, value) -> key to argumentText(name, key, value) }
        val run = tools.submit(identity, name, arguments)
        val runId = run["id"] as String
        val deadline = System.currentTimeMillis() + TIMEOUT_MILLIS
        while (System.currentTimeMillis() < deadline) {
            val view = tools.result(identity, runId) ?: break
            when (view["state"]) {
                "COMPLETED", "FAILED" -> return toolResult(name, view)
                "WAITING_APPROVAL" -> { tools.cancel(identity, runId); return toolError(name, "Approval required in NodeLLM; MCP exposes only ALLOW tools") }
                "WAITING_INPUT" -> { tools.cancel(identity, runId); return toolError(name, "Tool needs input in a NodeLLM chat; not available over MCP") }
                "CANCELLED" -> return toolError(name, "Tool run was cancelled")
            }
            Thread.sleep(20)
        }
        tools.cancel(identity, runId)
        throw RpcFailure(-32000, "Tool $name timed out")
    }

    private fun toolResult(name: String, view: Map<String, Any?>): JsonObject {
        val execution = view["result"] as? ToolExecution
        val failed = view["state"] == "FAILED" || execution?.failed == true
        val text = if (failed) (view["error"] as? String) ?: execution?.output ?: "Tool failed." else execution?.output ?: ""
        return JsonObject().apply {
            add("content", JsonArray().apply { add(JsonObject().apply { addProperty("type", "text"); addProperty("text", text) }) })
            addProperty("isError", failed)
            add("structuredContent", JsonObject().apply {
                addProperty("tool", name); addProperty("state", view["state"] as String)
                execution?.metadata?.let { add("metadata", ModelJson.gson.toJsonTree(it)) }
            })
        }
    }
    private fun toolError(name: String, text: String): JsonObject = JsonObject().apply {
        add("content", JsonArray().apply { add(JsonObject().apply { addProperty("type", "text"); addProperty("text", text) }) })
        addProperty("isError", true); add("structuredContent", JsonObject().apply { addProperty("tool", name) })
    }

    private fun argumentText(tool: String, key: String, value: JsonElement): String = when {
        value.isJsonNull -> throw RpcFailure(-32602, "Argument $key for $tool must not be null")
        value.isJsonPrimitive && value.asJsonPrimitive.isString -> value.asString
        value.isJsonPrimitive && value.asJsonPrimitive.isBoolean -> value.asBoolean.toString()
        value.isJsonPrimitive && value.asJsonPrimitive.isNumber -> value.asNumber.toString()
        else -> ModelJson.write(value)
    }

    private fun inputSchema(schema: ModelTool): JsonObject {
        val properties = JsonObject(); val required = JsonArray()
        for ((key, description) in schema.arguments) {
            val property = JsonObject(); property.addProperty("description", description)
            when (val type = schema.typeOf(key)) {
                is ArgumentType.Integer -> { property.addProperty("type", "integer"); property.addProperty("minimum", type.min); property.addProperty("maximum", type.max) }
                ArgumentType.Boolean -> property.addProperty("type", "boolean")
                is ArgumentType.Choice -> { property.addProperty("type", "string"); property.add("enum", JsonArray().apply { type.values.forEach { add(JsonPrimitive(it)) } }) }
                ArgumentType.TextList -> { property.addProperty("type", "array"); property.add("items", JsonObject().apply { addProperty("type", "string") }) }
                else -> property.addProperty("type", "string")
            }
            properties.add(key, property)
            if (key !in schema.optional) required.add(key)
        }
        return JsonObject().apply { addProperty("type", "object"); addProperty("additionalProperties", false); add("properties", properties); add("required", required) }
    }

    private fun JsonObject.params(): JsonObject = get("params")?.takeIf { it.isJsonObject }?.asJsonObject ?: JsonObject()
    private fun result(id: JsonElement?, value: JsonObject): Reply = Reply.json(200, JsonObject().apply { addProperty("jsonrpc", "2.0"); add("id", id?.deepCopy() ?: com.google.gson.JsonNull.INSTANCE); add("result", value) })
    private fun rpc(id: JsonElement?, code: Int, message: String): Reply = Reply.json(if (code == -32700) 400 else 200, JsonObject().apply { addProperty("jsonrpc", "2.0"); add("id", id?.deepCopy() ?: com.google.gson.JsonNull.INSTANCE); add("error", JsonObject().apply { addProperty("code", code); addProperty("message", message.take(512)) }) })

    private class RpcFailure(val code: Int, message: String) : RuntimeException(message)
    companion object { const val PATH = "/mcp"; const val PROTOCOL = "2025-06-18"; private val SUPPORTED_PROTOCOLS = setOf(PROTOCOL, "2025-03-26", "2024-11-05"); private const val TIMEOUT_MILLIS = 30_000 }
}
