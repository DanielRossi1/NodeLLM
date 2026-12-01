package nodellm.android

import com.google.gson.JsonParser
import nodellm.core.*
import nodellm.gateway.*
import java.io.File
import java.net.URL
import java.security.KeyStore
import javax.net.ssl.*

/** Separate fixture registry/model: no production master grants or model selection. */
object NativeApiSmoke {
    fun check(node: NodeRuntime, file: File): Map<String, Any> {
        val backend = NativeBackend()
        // 2048 is the app's minimum automatic context; 512 cannot hold the default system prompt plus the 256-token disconnect request.
        backend.load(file, "smoke", 2048, 2)
        val keys = KeyRegistry()
        val master = Identity("fixture", "fixture-native", Role.MASTER, emptySet())
        val key = keys.issue(master, Channel.NATIVE, "fixture-user", nodellm.core.Scopes.user)
        val identity = keys.authenticate(key.secret)!!
        val engine = JobEngine(PriorityScheduler(QueuePolicy()), backend, keys::active)
        val server = AndroidServer(node, Gateway(keys, engine, 30_000), 0)
        val tlsIdentity = TlsIdentity(node)
        server.makeSecure(tlsIdentity.context().serverSocketFactory, arrayOf("TLSv1.2"))
        val trust = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null); setCertificateEntry("fixture-node", tlsIdentity.certificate)
        }
        val managers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(trust) }
        val tls = SSLContext.getInstance("TLS").apply { init(null, managers.trustManagers, null) }
        try {
            server.start(5000, false)
            fun connection(tokens: Int = 16, stream: Boolean = false, origin: String? = null): HttpsURLConnection {
                val connection = URL("https://127.0.0.1:${server.listeningPort}/v1/chat/completions")
                    .openConnection() as HttpsURLConnection
                connection.sslSocketFactory = tls.socketFactory
                connection.connectTimeout = 5000; connection.readTimeout = 30_000
                connection.requestMethod = "POST"; connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.setRequestProperty("Authorization", "Bearer ${key.secret}")
                origin?.let { connection.setRequestProperty("Origin", it) }
                val request = """{"model":"smoke","messages":[{"role":"user","content":"Say hello. /no_think"}],"temperature":0,"max_completion_tokens":$tokens,"stream":$stream}"""
                connection.outputStream.use { it.write(request.toByteArray()) }
                return connection
            }
            val rejected = connection(origin = "https://evil.example")
            try { check(rejected.responseCode == 403) } finally { rejected.disconnect() }
            val normal = connection()
            val result = try {
                check(normal.responseCode == 200)
                normal.inputStream.reader().use { JsonParser.parseReader(it).asJsonObject }
            } finally { normal.disconnect() }
            val expected = result["choices"].asJsonArray[0].asJsonObject["message"].asJsonObject["content"].asString
            check(expected.isNotBlank())
            val usage = result["usage"].asJsonObject
            check(usage["completion_tokens"].asInt in 1..16 && usage["prompt_tokens"].asInt > 0)
            check(usage["total_tokens"].asInt == usage["prompt_tokens"].asInt + usage["completion_tokens"].asInt)
            val streaming = connection(stream = true)
            val text = StringBuilder()
            var frames = 0
            var finalReason: String? = null
            try {
                check(streaming.responseCode == 200 && streaming.contentType.startsWith("text/event-stream"))
                streaming.inputStream.bufferedReader().use { reader ->
                    while (true) {
                        val line = reader.readLine() ?: error("SSE closed before DONE")
                        if (!line.startsWith("data: ")) continue
                        val data = line.removePrefix("data: ")
                        if (data == "[DONE]") break
                        val event = JsonParser.parseString(data).asJsonObject
                        check(!event.has("error") && event["model"].asString == "smoke")
                        val choice = event["choices"].asJsonArray[0].asJsonObject
                        val delta = choice["delta"].asJsonObject
                        if (delta.has("content")) text.append(delta["content"].asString)
                        if (!choice["finish_reason"].isJsonNull) finalReason = choice["finish_reason"].asString
                        frames++
                    }
                }
            } finally { streaming.disconnect() }
            check(text.toString() == expected && frames >= 3)
            check(finalReason == result["choices"].asJsonArray[0].asJsonObject["finish_reason"].asString)
            val limited = connection(tokens = 1)
            try {
                val value = limited.inputStream.reader().use { JsonParser.parseReader(it).asJsonObject }
                check(value["choices"].asJsonArray[0].asJsonObject["finish_reason"].asString == "length")
                check(value["usage"].asJsonObject["completion_tokens"].asInt == 1)
            } finally { limited.disconnect() }
            DisconnectSmoke.check(tls, server.listeningPort, key.secret, engine, identity)
            return mapOf("httpsInference" to true, "sseFrames" to frames, "streamMatchesJson" to true,
                "usage" to mapOf("prompt" to usage["prompt_tokens"].asInt, "completion" to usage["completion_tokens"].asInt),
                "originRejected" to true, "lengthReason" to true, "disconnectCancelled" to true)
        } finally { server.stop(); engine.close() }
    }
}
