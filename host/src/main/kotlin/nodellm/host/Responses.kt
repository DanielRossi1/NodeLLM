package nodellm.host

import com.google.gson.Gson
import com.sun.net.httpserver.HttpExchange
import nodellm.gateway.WebAssets

object Responses {
    val gson = Gson()
    fun headers(exchange: HttpExchange, type: String, extra: Map<String, String> = emptyMap()) {
        exchange.responseHeaders.apply {
            set("Content-Type", type)
            WebAssets.headersFor(exchange.requestURI.path).forEach { (key, value) -> set(key, value) }
            extra.forEach { (key, value) -> set(key, value) }
        }
    }
    fun send(exchange: HttpExchange, status: Int, content: ByteArray,
             type: String = "application/json; charset=utf-8", extra: Map<String, String> = emptyMap()) {
        headers(exchange, type, extra)
        exchange.sendResponseHeaders(status, content.size.toLong())
        exchange.responseBody.use { it.write(content) }
    }
    fun json(exchange: HttpExchange, status: Int, value: Any) =
        send(exchange, status, gson.toJson(value).toByteArray(Charsets.UTF_8))
    fun error(exchange: HttpExchange, status: Int, code: String, message: String) =
        json(exchange, status, mapOf("code" to code, "message" to message))
}
