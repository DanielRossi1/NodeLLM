package nodellm.gateway

import nodellm.core.*

class ToolRoutes(private val broker: ToolBroker?) {
    fun handle(identity: Identity, native: Boolean, method: String, path: String, type: String?, body: ByteArray): Reply? {
        if (path == SandboxRoutes.PATH) return SandboxRoutes.reply(method)
        if (path == McpServerRoutes.PATH) return McpServerRoutes(broker).handle(identity, method, path, type, body)
        if (!path.startsWith("/api/tools") && !path.startsWith("/api/admin/tool-approvals")) return null
        if (path.startsWith("/api/admin/") && !native) return Reply.error(403, "NATIVE_MASTER_REQUIRED", "Approve tools in the app on the phone.")
        val tools = broker ?: return Reply.error(503, "TOOLS_UNAVAILABLE", "Tool executors are unavailable on this runtime.")
        return try {
            if (body.size > 65_536) return Reply.error(413, "BODY_TOO_LARGE", "Request exceeds 64 KiB.")
            if (method == "POST" && type?.substringBefore(';') != "application/json") return Reply.error(415, "JSON_REQUIRED", "JSON is required.")
            when {
                path == "/api/tools" && method == "GET" -> Reply.json(200, mapOf("tools" to tools.definitions(identity)))
                path == "/api/tools/runs" && method == "POST" -> {
                    val data = JsonInput.objectFrom(body)
                    ArgumentRules.require(data.keySet() == setOf("tool", "arguments")) { "The body must be a JSON object with exactly tool and arguments." }
                    ArgumentRules.require(data.get("tool").isJsonPrimitive && data.getAsJsonPrimitive("tool").isString) { "tool must be a string naming the tool." }
                    ArgumentRules.require(data.get("arguments").isJsonObject) { "arguments must be a JSON object." }
                    val args = data.getAsJsonObject("arguments").entrySet().associate { (key, value) ->
                        ArgumentRules.require(value.isJsonPrimitive && value.asJsonPrimitive.isString) { "Argument $key must be a string; encode lists and objects as JSON text." }
                        key to value.asString
                    }
                    Reply.json(202, tools.submit(identity, data.get("tool").asString, args))
                }
                path.startsWith("/api/tools/runs/") && path.endsWith("/answer") && method=="POST" -> {
                    val id=path.removePrefix("/api/tools/runs/").removeSuffix("/answer");java.util.UUID.fromString(id)
                    val data=JsonInput.objectFrom(body);require(data.keySet()==setOf("answer"));val text=data.get("answer")
                    require(text.isJsonPrimitive && text.asJsonPrimitive.isString)
                    tools.answer(identity,id,text.asString)?.let { Reply.json(200,it) } ?: missing()
                }
                path.startsWith("/api/tools/runs/") -> {
                    val id = path.removePrefix("/api/tools/runs/")
                    when (method) {
                        "GET" -> tools.result(identity, id)?.let { Reply.json(200, it) } ?: missing()
                        "DELETE" -> if (tools.cancel(identity, id)) Reply.json(200, mapOf("cancelled" to true)) else missing()
                        else -> Reply.error(405, "METHOD_NOT_ALLOWED", "Method not supported.")
                    }
                }
                path == "/api/admin/tool-approvals" && method == "GET" -> Reply.json(200, mapOf("approvals" to tools.pending(identity, Channel.NATIVE)))
                path.startsWith("/api/admin/tool-approvals/") && method == "POST" -> {
                    val data = JsonInput.objectFrom(body)
                    require(data.keySet() == setOf("allow") && data.get("allow").isJsonPrimitive && data.getAsJsonPrimitive("allow").isBoolean)
                    Reply.json(200, tools.approve(identity, Channel.NATIVE, path.removePrefix("/api/admin/tool-approvals/"), data.get("allow").asBoolean))
                }
                else -> missing()
            }
        } catch (error: ToolDenied) { Reply.error(403, "TOOL_DENIED", error.message!!) }
        catch (error: ToolUnavailable) { Reply.error(503, "TOOL_UNAVAILABLE", error.message!!) }
        catch (error: QueueFull) { Reply.error(429, "TOOL_QUEUE_FULL", error.message!!) }
        catch (error: ToolArgumentError) { Reply.error(400, "INVALID_TOOL_REQUEST", error.clientMessage) }
        catch (_: RuntimeException) { Reply.error(400, "INVALID_TOOL_REQUEST", "Invalid tool or arguments.") }
    }
    private fun missing() = Reply.error(404, "NOT_FOUND", "Execution unavailable.")
}
