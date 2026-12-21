package nodellm.host

import com.sun.net.httpserver.HttpExchange
import nodellm.gateway.Gateway
import nodellm.gateway.Reply
import nodellm.gateway.RequestBodyLimits

class ApiRoutes(private val gateway: Gateway) {
    fun handle(exchange: HttpExchange) {
        val method = exchange.requestMethod
        val path = exchange.requestURI.path
        val credential = Gateway.credential(exchange.requestHeaders.getFirst("Authorization"), exchange.requestHeaders.getFirst("x-api-key"))
        // Authentication comes before the body is read, as on the phone: an unauthenticated request never costs a read.
        val reply = gateway.preflight(method, path, credential) ?: readBody(exchange, method, path, exchange.requestHeaders.getFirst("Content-Type")).let { (limit, body) ->
            if (body == null) RequestBodyLimits.tooLarge(limit)
            else gateway.dispatch(method, path, credential, exchange.requestHeaders.getFirst("Content-Type"), body, preflighted = true)
        }
        send(exchange, reply)
    }

    /** Reads at most the route's limit plus one byte; null when the body is larger than the limit. */
    private fun readBody(exchange: HttpExchange, method: String, path: String, contentType: String?): Pair<Int, ByteArray?> {
        val limit = RequestBodyLimits.maximumBytes(method, path, contentType)
        val body = exchange.requestBody.use { it.readNBytes(limit + 1) }
        return limit to body.takeIf { it.size <= limit }
    }

    private fun send(exchange: HttpExchange, reply: Reply) {
        val stream = reply.stream
        val bytes = reply.bytes
        if (bytes != null) Responses.send(exchange, reply.status, bytes, reply.headers["Content-Type"] ?: "application/octet-stream", reply.headers - "Content-Type")
        else if (stream == null) Responses.send(exchange, reply.status, reply.body.toByteArray(Charsets.UTF_8), extra = reply.headers)
        else stream.use {
            Responses.headers(exchange, "text/event-stream; charset=utf-8", reply.headers)
            exchange.sendResponseHeaders(reply.status, 0)
            exchange.responseBody.use { output ->
                val buffer = ByteArray(4096)
                while (true) {
                    val count = stream.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count); output.flush()
                }
            }
        }
    }
}
