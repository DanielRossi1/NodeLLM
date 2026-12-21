package nodellm.gateway

import com.google.gson.JsonObject

/** Host only: argument is the owned Python fixture base URL, never a real MCP service. */
fun main(args: Array<String>) {
    require(args.size == 1)
    val base = java.net.URI(args[0])
    require(base.scheme == "http" && base.host in setOf("127.0.0.1", "localhost") && base.port > 0)
    fun client(mode: String) = McpClient(args[0].trimEnd('/') + "/$mode", "owned-fixture-token", 1500, HttpMcpTransport(network = nodellm.android.JavaMcpNetwork))
    val plain = client("json")
    check(plain.tools().map { it.name } == listOf("echo"))
    check(plain.call("echo", JsonObject()) == ("owned fixture reply" to false))
    val start = System.nanoTime()
    check(client("sse-open").tools().map { it.name } == listOf("echo"))
    check((System.nanoTime() - start) / 1_000_000 < 2500) { "Waited for EOF instead of the matching SSE reply" }
    for (mode in listOf("repeated-cursor", "fresh-cursor")) {
        val result = runCatching { client(mode).tools() }
        result.getOrNull()?.let { check(it.isEmpty()) }
        check("508" !in result.exceptionOrNull()?.message.orEmpty()) { "Reached fixture safety ceiling instead of client pagination bounds" }
    }
    // HTTP 404 on a request with a session id: a new initialize without the old id, then the request is retried once; close() deletes.
    client("expired-session").use { expired ->
        check(expired.tools().map { it.name } == listOf("echo")) { "the expired session is restarted" }
        check(expired.call("echo", JsonObject()) == ("owned fixture reply" to false))
    }
    check(runCatching { client("oversized").tools() }.isFailure)
    check(runCatching { client("deep").tools() }.isFailure) { "deeply nested MCP replies are refused by the depth guard, client stays alive" }
    check(runCatching { client("redirect").tools() }.isFailure)
    check(runCatching { client("rpc-error").tools() }.exceptionOrNull()?.message?.contains("Synthetic fixture error") == true)
    var reads = 0
    val endlessLine = object : java.io.InputStream() {
        override fun read(): Int {
            reads++
            if (reads > 2 * McpClient.MAX_BYTES) throw AssertionError("Read two MiB without a line boundary")
            return 'x'.code
        }
    }
    val lineFailure = runCatching { McpClient.reply(endlessLine, 2) }.exceptionOrNull()
    check(lineFailure is IllegalStateException && lineFailure.message.orEmpty().contains("exceeds")) {
        "SSE byte budget must be enforced while reading, before an unbounded readLine allocation"
    }
    println("MCP wire fixture passed: JSON/session/call, open SSE matching id, cursor bounds, oversized body, redirect and RPC error")
}
