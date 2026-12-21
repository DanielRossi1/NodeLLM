package nodellm.gateway

import com.google.gson.JsonObject

/**
 * One tool of the built-in MCP server. [handler] receives the call's arguments and returns the text the model reads;
 * invalid arguments throw IllegalArgumentException, which becomes a failed call. Handlers are pure apart from the
 * injected sources they were built with. [description] is at most 200 characters, written for small models.
 * [service] is set for a bridge to an Android service: the tool is hidden and refused until the owner switches it on.
 * A tool that returns pictures is created with [withImages]; the node stores them for the caller (see [ToolOutput]).
 */
class BuiltinTool private constructor(private val produce: (JsonObject) -> ToolOutput, val name: String, val description: String, inputSchema: String,
                                      val service: BuiltinService?) {
    constructor(name: String, description: String, inputSchema: String, service: BuiltinService? = null, handler: (JsonObject) -> String) :
        this({ arguments -> ToolOutput(handler(arguments)) }, name, description, inputSchema, service)

    val schema: JsonObject = ModelJson.parse(inputSchema).asJsonObject
    /** The text the model reads; for a tool that returns pictures, its text only. */
    val handler: (JsonObject) -> String = { arguments -> produce(arguments).text }

    init {
        require(name.matches(Regex("[a-z_]{1,32}"))) { "A built-in tool name is lowercase letters and underscores" }
        require(description.length in 1..200) { "A built-in tool description is 1 to 200 characters" }
    }

    /** Runs the tool and returns its text with the pictures it produced. */
    fun output(arguments: JsonObject): ToolOutput = produce(arguments)

    companion object {
        /** A tool whose handler returns [ToolOutput]: text for the model and pictures for the caller. Same naming and argument rules as the plain constructor. */
        fun withImages(name: String, description: String, inputSchema: String, service: BuiltinService? = null, handler: (JsonObject) -> ToolOutput): BuiltinTool =
            BuiltinTool(handler, name, description, inputSchema, service)
    }
}

/**
 * The built-in MCP server: tools that run inside the app, with no socket and no network. Discovery, mcp.tools and mcp.call
 * reach it through the registry of [McpServers], so approval, result limits and untrusted-data wrapping are the same as for
 * external servers. The master can disable it and its tools; it cannot be removed, and its tools grant no permissions.
 * Android service bridges are read-only tools with an owner switch per service ([BuiltinService]).
 */
class BuiltinTools(private val registry: List<BuiltinTool>, val permissions: ServicePermissions = ServicePermissions.NONE,
                   internal val switches: ServiceSwitchView = ServiceSwitchView()) {
    init { require(registry.map { it.name }.distinct().size == registry.size) { "Built-in tool names must be unique" } }

    fun all(): List<BuiltinTool> = registry
    fun find(name: String): BuiltinTool? = registry.find { it.name == name }

    companion object {
        /** Fixed identity of the built-in server; the admin page and the lane rules key on it. */
        const val SERVER_ID = "builtin"
        const val SERVER_NAME = "Built-in tools"

        /** Whether a model's mcp.call server name points at the built-in server. */
        fun answersTo(serverName: String): Boolean = serverName == SERVER_ID || serverName == SERVER_NAME

        fun standard(clock: () -> Long = System::currentTimeMillis, device: DeviceStatusSource = DeviceStatusSource.NONE,
                     sources: ServiceSources = ServiceSources.NONE): BuiltinTools =
            ServiceSwitchView().let { switches -> BuiltinTools(BuiltinToolSet.all(clock, device, sources, switches = switches), sources.permissions, switches) }
    }
}

/**
 * The built-in server as an McpConnection. In-process: no socket, no timeout, no network. Tools of a service that is not
 * in [switchedOn] are neither listed nor run; a call to one returns the owner's off text, without reading anything.
 */
internal class BuiltinConnection(private val tools: BuiltinTools, private val switchedOn: Set<BuiltinService> = emptySet()) : McpConnection {
    override fun tools(): List<McpClient.Tool> = tools.all().filter(::offered).map { McpClient.Tool(it.name, it.description, it.schema) }

    override fun call(name: String, arguments: JsonObject): Pair<String, Boolean> = callWithImages(name, arguments).let { it.text to it.failed }

    override fun callWithImages(name: String, arguments: JsonObject): McpToolResult {
        val tool = tools.find(name) ?: return McpToolResult("Unknown built-in tool: $name", true)
        tool.service?.takeIf { it !in switchedOn }?.let { return McpToolResult(it.offText, true) }
        return try { tool.output(arguments).let { McpToolResult(it.text, false, it.images.take(ToolImage.MAXIMUM_PER_RESULT)) } }
        catch (error: IllegalArgumentException) { McpToolResult(error.message ?: "Invalid arguments.", true) }
        catch (error: ServicePermissionDenied) { McpToolResult(error.message ?: "Android permission not granted.", true) }
        catch (error: ServiceUnavailable) { McpToolResult(error.message ?: "Not available on this device.", true) }
    }

    private fun offered(tool: BuiltinTool): Boolean = tool.service == null || tool.service in switchedOn
}
