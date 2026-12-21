package nodellm.gateway

import java.nio.file.Files

/**
 * Live HTTPS against a fake MCP server with throwaway keytool certificates: pinned accept and reject, expiry under a pin,
 * hostname checks only for pinned servers, system trust refusing a self-signed server, and redirects that cannot escape.
 */
fun main() {
    val dir = Files.createTempDirectory("mcp-pins").toFile()
    val good = TlsFixtures.certificate(dir, "nas.example")
    val expired = TlsFixtures.certificate(dir, "old.example", startDays = -400)
    val other = TlsFixtures.certificate(dir, "other.example")
    val pinned = TlsTrust(TrustMode.PINNED, good.sha256)
    fun client(url: String, trust: TlsTrust, source: UserCertificateSource = UserCertificateSource.NONE) =
        McpClient(url, null, 5_000, HttpMcpTransport(source, nodellm.android.JavaMcpNetwork), trust)
    fun failureOf(block: () -> Unit): Throwable? = runCatching(block).exceptionOrNull()

    FakeTlsMcpServer(good).use { server ->
        // The pin is the trust: the name on the certificate (nas.example) does not match 127.0.0.1, and the pinned server is still accepted.
        check(client(server.url, pinned).tools().single().name == "echo") { "a pinned leaf is accepted despite the name mismatch" }
        check(failureOf { client(server.url, TlsTrust(TrustMode.PINNED, other.sha256)).tools() } != null) { "a wrong pin is refused" }
        check(failureOf { client(server.url, TlsTrust.SYSTEM).tools() } != null) { "system trust refuses a self-signed server" }
        // userCa keeps hostname checks: the same certificate, trusted as a user CA, is refused for the wrong name.
        check(failureOf { client(server.url, TlsTrust(TrustMode.USER_CA), UserCertificateSource { listOf(good.certificate) }).tools() } != null) {
            "userCa refuses a name mismatch"
        }
        // Through the registry, with the default client factory: the same pin is used for the listing and the call.
        val vault = McpMemoryVault()
        val registry = McpServers(null, vault, client = { url, token, tls -> McpClient(url, token, tls = tls, transport = HttpMcpTransport(network = nodellm.android.JavaMcpNetwork)) }).withoutBuiltin()
        val record = registry.add("nas", server.url, null, tlsTrust = pinned)
        registry.update(record.id, true, null, null)
        check(registry.tools(record.id).single().name == "echo") { "a pinned server answers through the registry" }
        check(registry.status(registry.list().single()).state == "enabled") { "the pinned server is enabled and reachable" }
    }

    FakeTlsMcpServer(expired).use { server ->
        check(failureOf { client(server.url, TlsTrust(TrustMode.PINNED, expired.sha256)).tools() } != null) {
            "an expired certificate is refused even when its pin matches"
        }
    }

    // A redirect is never followed: the target is never contacted, and the answer is a refusal, not a second pinned request.
    FakeTlsMcpServer(other).use { elsewhere ->
        FakeTlsMcpServer(good, redirectTo = elsewhere.url).use { redirecting ->
            val refusal = failureOf { client(redirecting.url, pinned).tools() }
            check(refusal?.message?.contains("HTTP 302") == true) { "a redirect is reported, not followed: ${refusal?.message}" }
            check(elsewhere.requests.get() == 0) { "the redirect target is never contacted" }
        }
    }

    println("MCP pinned TLS checks passed: pin accept and reject, expiry under a pin, hostname checks only off for pinned, system refuses self-signed, redirects stay put")
}
