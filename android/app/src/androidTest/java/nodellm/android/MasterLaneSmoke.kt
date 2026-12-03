package nodellm.android

import com.google.gson.JsonParser
import nodellm.core.*
import nodellm.gateway.*
import java.io.File
import java.net.URL
import java.security.KeyStore
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.*

/** Real model, real HTTPS clients: the phone master runs right after the job in progress. */
object MasterLaneSmoke {
    fun check(node: NodeRuntime, file: File): Map<String, Any> {
        val starts = Collections.synchronizedList(mutableListOf<Pair<String, Long>>())
        // First streamed text per job name: proves the client job is generating before the master is submitted.
        val firstText = ConcurrentHashMap<String, Long>()
        // 2048 (the app's minimum automatic context): the default prompt of a job plus the 256-token client answer must fit.
        val native = NativeBackend().apply { load(file, "smoke", 2048, 2) }
        val backend = object : InferenceBackend by native {
            override fun generate(model: String, messages: List<ChatMessage>, parameters: GenerationParameters,
                                  cancelled: () -> Boolean, onText: (String) -> Unit): GenerationOutcome {
                val name = messages.last().content.substringBefore(':')
                starts += name to System.nanoTime()
                return native.generate(model, messages, parameters, cancelled) { text ->
                    firstText.putIfAbsent(name, System.nanoTime()); onText(text)
                }
            }
            override fun generateInLane(master: Boolean, model: String, messages: List<ChatMessage>, parameters: GenerationParameters,
                                        cancelled: () -> Boolean, onText: (String) -> Unit) = generate(model, messages, parameters, cancelled, onText)
        }
        val keys = KeyRegistry()
        val master = Identity("fixture-master", "fixture-native", Role.MASTER, Scopes.user)
        val first = keys.issue(master, Channel.NATIVE, "client-a", Scopes.user)
        val second = keys.issue(master, Channel.NATIVE, "client-b", Scopes.user, ClientSettings(priority = PriorityLevel.HIGH.weight))
        val engine = JobEngine(PriorityScheduler(QueuePolicy(keys::priority)), backend, { it == master || keys.active(it) })
        val gateway = Gateway(keys, engine, 30_000)
        val server = AndroidServer(node, gateway, 0)
        val identity = TlsIdentity(node)
        server.makeSecure(identity.context().serverSocketFactory, arrayOf("TLSv1.2"))
        val trust = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null); setCertificateEntry("node", identity.certificate) }
        val tls = SSLContext.getInstance("TLS").apply {
            init(null, TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(trust) }.trustManagers, null)
        }
        // The first client asks for a long answer so the job is still generating when the others arrive; the others stay short.
        val longTask = "write the numbers from one to two hundred, one per line."
        val shortTask = "count from one to twenty."
        val body = { name: String, task: String, tokens: Int ->
            """{"messages":[{"role":"user","content":"$name: $task /no_think"}],"parameters":{"temperature":0,"maximumTokens":$tokens}}"""
        }
        try {
            server.start(5000, false)
            fun submit(secret: String, payload: String): String {
                val connection = URL("https://127.0.0.1:${server.listeningPort}/api/jobs").openConnection() as HttpsURLConnection
                connection.sslSocketFactory = tls.socketFactory; connection.requestMethod = "POST"; connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json"); connection.setRequestProperty("Authorization", "Bearer $secret")
                connection.outputStream.use { it.write(payload.toByteArray()) }
                return try { check(connection.responseCode == 202); JsonParser.parseReader(connection.inputStream.reader()).asJsonObject["id"].asString }
                finally { connection.disconnect() }
            }
            val running = submit(first.secret, body("client-a", longTask, 256))
            await { engine.adminJobs(master, Channel.NATIVE).any { it["id"] == running && it["state"] == JobState.RUNNING } && firstText.containsKey("client-a") }
            submit(second.secret, body("client-b", shortTask, 48))
            val submitted = System.nanoTime()
            val reply = gateway.nativeDispatch(master, "POST", "/api/jobs", "application/json", body("master", shortTask, 8).toByteArray())
            check(reply.status == 202) { reply.body }
            val clientNow = engine.adminJobs(master, Channel.NATIVE).first { it["id"] == running }
            check(clientNow["state"] == JobState.RUNNING) {
                "Client job was ${clientNow["state"]} with ${clientNow["completionTokens"]} completion tokens when the master was submitted"
            }
            await { starts.size == 3 }
            val order = starts.map { it.first }
            check(order == listOf("client-a", "master", "client-b")) { "Order $order" }
            // The master starts only after the running client has finished, so its final state must be COMPLETED.
            val clientFinal = engine.adminJobs(master, Channel.NATIVE).first { it["id"] == running }["state"]
            check(clientFinal == JobState.COMPLETED) { "Client job ended as $clientFinal" }
            val masterWait = (starts[1].second - submitted) / 1_000_000
            await { engine.idle() }
            return mapOf("order" to order, "masterWaitMs" to masterWait, "clientsOverHttps" to 2,
                "highPriorityClientOvertaken" to true, "runningClientPreempted" to false,
                "runningClientFirstTextBeforeMaster" to ((firstText["client-a"] ?: 0L) < starts[1].second))
        } finally { server.stop(); engine.close() }
    }

    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 120_000_000_000L
        while (!condition()) { check(System.nanoTime() < deadline) { "Master lane smoke timed out" }; Thread.sleep(10) }
    }
}
