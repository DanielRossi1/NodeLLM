package nodellm.android

import com.google.gson.JsonParser
import nodellm.core.Identity
import nodellm.core.JobState
import nodellm.gateway.JobEngine
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import nodellm.gateway.result

/** Close the TCP/TLS transport without HttpsURLConnection's response-draining behavior. */
object DisconnectSmoke {
    fun check(tls: SSLContext, port: Int, secret: String, engine: JobEngine, identity: Identity) {
        var id: String? = null
        (tls.socketFactory.createSocket("127.0.0.1", port) as SSLSocket).use { socket ->
            socket.soTimeout = 5000
            socket.sslParameters = socket.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
            socket.startHandshake()
            val body = """{"model":"smoke","messages":[{"role":"user","content":"Write a long story. /no_think"}],"temperature":0,"max_completion_tokens":256,"stream":true}"""
                .toByteArray(Charsets.UTF_8)
            val headers = "POST /v1/chat/completions HTTP/1.1\r\nHost: 127.0.0.1:$port\r\n" +
                "Authorization: Bearer $secret\r\nContent-Type: application/json\r\n" +
                "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n"
            socket.outputStream.write(headers.toByteArray(Charsets.US_ASCII))
            socket.outputStream.write(body); socket.outputStream.flush()
            val reader = socket.inputStream.bufferedReader(Charsets.UTF_8)
            check(reader.readLine().startsWith("HTTP/1.1 200"))
            while (id == null) {
                val line = reader.readLine() ?: error("Connection closed before first SSE event")
                if (line.startsWith("data: ")) id = JsonParser.parseString(line.removePrefix("data: "))
                    .asJsonObject["id"].asString.removePrefix("chatcmpl-")
            }
            // Abort the transport immediately after the role event, before reading generated text.
            socket.setSoLinger(true, 0)
        }
        val deadline = System.nanoTime() + 10_000_000_000
        while (!engine.idle()) {
            check(System.nanoTime() < deadline) { "Disconnected worker did not stop" }; Thread.sleep(25)
        }
        val result = engine.result(identity, id!!)
        val state = result?.get("state")
        check(state == JobState.CANCELLED) { "Disconnected job state: $state; error=${result?.get("error")}; outcome=${result?.get("outcome")}" }
    }
}
