package nodellm.gateway

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import java.io.File
import java.net.InetSocketAddress
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext

/** A throwaway certificate generated with the JDK's keytool: its PKCS12 file and its leaf certificate. */
internal class TlsCertificateFixture(val keyStoreFile: File, val certificate: X509Certificate) {
    val sha256: String get() = CertificateFingerprint.sha256(certificate)
}

internal object TlsFixtures {
    const val PASSWORD = "changeit"
    private const val ALIAS = "fixture"

    /**
     * A self-signed certificate for [dnsName] only (no IP entry, so 127.0.0.1 is a name mismatch on purpose). [startDays] is
     * relative to now: a negative value starting in the past. Its validity is [validityDays] from that start.
     */
    fun certificate(directory: File, dnsName: String, startDays: Int = -1, validityDays: Int = 30): TlsCertificateFixture {
        val file = directory.resolve("$dnsName-${startDays}d.p12")
        val keytool = File(System.getProperty("java.home"), "bin/keytool").path
        val process = ProcessBuilder(keytool, "-genkeypair", "-alias", ALIAS, "-keyalg", "EC", "-groupname", "secp256r1",
            "-sigalg", "SHA256withECDSA", "-dname", "CN=$dnsName", "-ext", "san=dns:$dnsName", "-startdate", "${startDays}d",
            "-validity", validityDays.toString(), "-storetype", "PKCS12", "-keystore", file.path, "-storepass", PASSWORD, "-keypass", PASSWORD)
            .redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        check(process.waitFor() == 0) { "keytool failed: $output" }
        return TlsCertificateFixture(file, load(file).getCertificate(ALIAS) as X509Certificate)
    }

    fun load(file: File): KeyStore = KeyStore.getInstance("PKCS12").apply { file.inputStream().use { load(it, PASSWORD.toCharArray()) } }

    fun serverContext(fixture: TlsCertificateFixture): SSLContext {
        val managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(load(fixture.keyStoreFile), PASSWORD.toCharArray()) }
        return SSLContext.getInstance("TLS").apply { init(managers.keyManagers, null, null) }
    }
}

/**
 * A real HTTPS MCP server on 127.0.0.1 with a fixture certificate: it answers initialize, the initialized notification and
 * tools/list with one tool "echo". Every request is counted. With [redirectTo] it answers every request with a 302 instead.
 */
internal class FakeTlsMcpServer(fixture: TlsCertificateFixture, private val redirectTo: String? = null) : AutoCloseable {
    val requests = AtomicInteger()
    private val server = HttpsServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        httpsConfigurator = HttpsConfigurator(TlsFixtures.serverContext(fixture))
        createContext("/") { exchange -> requests.incrementAndGet(); answer(exchange) }
        start()
    }

    val url: String get() = "https://127.0.0.1:${server.address.port}/mcp"

    private fun answer(exchange: HttpExchange) {
        val body = exchange.requestBody.readBytes().decodeToString()
        if (redirectTo != null) { exchange.responseHeaders.add("Location", redirectTo); exchange.sendResponseHeaders(302, -1); exchange.close(); return }
        val id = Regex("\"id\":(\\d+)").find(body)?.groupValues?.get(1) ?: "0"
        when {
            "notifications/initialized" in body -> send(exchange, 202, "")
            "initialize" in body -> send(exchange, 200, """{"jsonrpc":"2.0","id":$id,"result":{"protocolVersion":"2025-06-18","capabilities":{},"serverInfo":{"name":"fake","version":"1"}}}""")
            "tools/list" in body -> send(exchange, 200, """{"jsonrpc":"2.0","id":$id,"result":{"tools":[{"name":"echo","description":"Echo","inputSchema":{"type":"object"}}]}}""")
            else -> send(exchange, 200, """{"jsonrpc":"2.0","id":$id,"error":{"code":-32601,"message":"unknown"}}""")
        }
    }

    private fun send(exchange: HttpExchange, status: Int, text: String) {
        val bytes = text.toByteArray()
        exchange.responseHeaders.add("Content-Type", "application/json")
        exchange.sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
        if (bytes.isNotEmpty()) exchange.responseBody.use { it.write(bytes) }
        exchange.close()
    }

    override fun close() = server.stop(0)
}
