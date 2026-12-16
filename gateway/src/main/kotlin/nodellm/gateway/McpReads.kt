package nodellm.gateway

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import java.net.URI

/** A read of a resource or prompt the server advertised, requested through mcp.call's pseudo-tools. */
internal sealed class McpRead {
    class Resource(val uri: String) : McpRead()
    class Prompt(val name: String, val arguments: Map<String, String>) : McpRead()
}

/**
 * Resources and prompts are read through the existing mcp.call tool, with two reserved names: `resource:read`
 * {"uri"} and `prompt:get` {"name", "arguments"}. Only what the server listed is read; results are text, capped, untrusted.
 */
internal object McpReads {
    const val RESOURCE = "resource:read"
    const val PROMPT = "prompt:get"
    /** Largest text returned to the model from one read (1 MiB, in characters). */
    const val MAX_CHARACTERS = 1 shl 20
    private const val MAX_URI = 2048
    private const val MAX_PROMPT_NAME = 64
    private const val MAX_PROMPT_ARGUMENTS = 16
    private const val MAX_PROMPT_VALUE = 2000
    private val localSchemes = setOf("file", "content", "jar", "android")

    /** Reserved names are never listed as server tools, so a server cannot shadow them. */
    fun isReserved(tool: String): Boolean = tool == RESOURCE || tool == PROMPT

    /** Null for an ordinary tool; for a reserved name, validates the arguments and returns the read. */
    fun parse(tool: String, arguments: JsonObject): McpRead? = when (tool) {
        RESOURCE -> {
            require(arguments.keySet().all { it == "uri" }) { "$RESOURCE takes only the uri argument" }
            McpRead.Resource(resourceUri(text(arguments.get("uri"), "uri", MAX_URI)))
        }
        PROMPT -> {
            require(arguments.keySet().all { it == "name" || it == "arguments" }) { "$PROMPT takes name and arguments" }
            McpRead.Prompt(text(arguments.get("name"), "name", MAX_PROMPT_NAME), promptArguments(arguments.get("arguments")))
        }
        else -> null
    }

    /** Any scheme except the local ones: a path or a file:// URI is never read on the node's behalf. */
    fun resourceUri(value: String): String {
        require(value.none { it.isISOControl() }) { "The resource URI contains control characters" }
        val scheme = runCatching { URI(value).scheme }.getOrNull()
        require(scheme != null) { "$RESOURCE needs a URI from the server's resource list, with a scheme such as https://" }
        require(scheme.lowercase() !in localSchemes) { "Local files and content URIs cannot be read through MCP" }
        return value
    }

    /** Prompt arguments are text: numbers and booleans are written as text, objects and arrays are refused. */
    private fun promptArguments(element: JsonElement?): Map<String, String> {
        if (element == null || element.isJsonNull) return emptyMap()
        require(element.isJsonObject) { "$PROMPT arguments must be a JSON object" }
        val entries = element.asJsonObject.entrySet()
        require(entries.size <= MAX_PROMPT_ARGUMENTS) { "$PROMPT takes at most $MAX_PROMPT_ARGUMENTS arguments" }
        return entries.associate { (key, value) ->
            require(key.isNotBlank() && value.isJsonPrimitive) { "$PROMPT argument $key must be text, a number or a boolean" }
            require(value.asString.length <= MAX_PROMPT_VALUE) { "$PROMPT argument $key is too long" }
            key to value.asString
        }
    }

    private fun text(value: JsonElement?, field: String, maximum: Int): String {
        val text = value?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
        require(!text.isNullOrBlank() && text.length <= maximum) { "$field must be text of 1 to $maximum characters" }
        return text
    }

    /** Runs the read on an open connection; the answer is capped at [MAX_CHARACTERS]. */
    fun run(connection: McpConnection, read: McpRead): String = cap(when (read) {
        is McpRead.Resource -> connection.readResource(read.uri)
        is McpRead.Prompt -> connection.getPrompt(read.name, read.arguments)
    })

    fun cap(text: String): String = if (text.length <= MAX_CHARACTERS) text else text.take(MAX_CHARACTERS) + "\n[truncated at 1 MiB]"
}
