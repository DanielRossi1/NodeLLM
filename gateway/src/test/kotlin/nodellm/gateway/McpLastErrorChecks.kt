package nodellm.gateway

import java.io.IOException
import java.security.cert.CertificateException
import java.security.cert.CertificateExpiredException
import javax.net.ssl.SSLHandshakeException

/** The last error the admin page shows for an MCP server: actionable TLS wording, no secrets, a length cap, and its lifecycle. */
fun main() {
    fun tlsFailure(cause: Throwable) = SSLHandshakeException("Received fatal alert").apply { initCause(cause) }
    fun text(error: Throwable, trust: TlsTrust) = McpFailureText.describe(error, trust, nodellm.android.JavaMcpNetwork)

    val untrusted = tlsFailure(CertificateException("unable to find valid certification path to requested target"))
    check(text(untrusted, TlsTrust.SYSTEM).contains("set Certificate trust to 'Certificates installed on this phone', or pin the certificate")) {
        "an unknown issuer under system trust names the user CA option: ${text(untrusted, TlsTrust.SYSTEM)}"
    }
    check(text(untrusted, TlsTrust(TrustMode.USER_CA)).contains("even with the certificates installed on this phone")) { "an untrusted chain under userCa says so" }
    check(text(tlsFailure(CertificateException("The MCP server certificate is not the pinned certificate")), TlsTrust(TrustMode.PINNED, "ab".repeat(32)))
        .startsWith("The server's certificate changed since it was pinned. Check it and pin it again.")) { "a pin mismatch asks for a new pin" }
    check(text(tlsFailure(CertificateException("The pinned MCP server certificate is outside its validity dates")), TlsTrust(TrustMode.PINNED, "ab".repeat(32)))
        .contains("outside its validity dates")) { "a pinned certificate outside its dates is named" }
    check(text(tlsFailure(CertificateExpiredException("NotAfter: Mon")), TlsTrust.SYSTEM).contains("has expired")) { "an expired certificate is named as expired" }
    check(text(tlsFailure(CertificateException("The server certificate does not name this host")), TlsTrust(TrustMode.USER_CA))
        .contains("does not name this address")) { "a wrong host name is named" }
    check(text(tlsFailure(CertificateException("No subject alternative DNS name matching nas.example found.")), TlsTrust.SYSTEM)
        .contains("does not name this address")) { "the JDK host-name wording is named as a host mismatch, not as trust" }

    // Plain failures keep the server's own short words; anything else is a fixed sentence with the class name only.
    check(text(IOException("https://user:secret@nas.example/mcp Bearer s3cr3t"), TlsTrust.SYSTEM) == "The MCP server could not be reached.") {
        "a transport failure never copies its message"
    }
    check(text(IllegalStateException("The MCP server refused the credentials (HTTP 401)"), TlsTrust.SYSTEM) == "The MCP server refused the credentials (HTTP 401)") {
        "a refused credential keeps its status message"
    }
    // Network failures are named by type with fixed texts; the host, URL and token in their messages never appear.
    val secretHost = "https://user:secret@nas.example/mcp Bearer s3cr3t"
    for ((error, expected) in listOf(
        HostLookupTimeout("Could not resolve $secretHost within 5s.") to "The host name could not be resolved.",
        java.net.UnknownHostException(secretHost) to "The host name could not be resolved.",
        IOException("wrapped").apply { initCause(java.net.UnknownHostException(secretHost)) } to "The host name could not be resolved.",
        java.net.ConnectException(secretHost) to "The connection was refused.",
        java.net.SocketTimeoutException(secretHost) to "The server did not answer in time.",
        IOException("wrapped").apply { initCause(java.net.ConnectException(secretHost)) } to "The connection was refused.")) {
        check(text(error, TlsTrust.SYSTEM) == expected) { "${error.javaClass.simpleName} reads '${text(error, TlsTrust.SYSTEM)}', expected '$expected'" }
    }
    check(text(IllegalStateException("The MCP server refused the credentials (HTTP 401)").apply { initCause(java.net.ConnectException()) }, TlsTrust.SYSTEM).contains("refused the credentials")) { "a protocol message wins over a cause" }
    val long = text(IllegalStateException("The MCP server " + "x".repeat(2_000)), TlsTrust.SYSTEM)
    check(long.length <= McpFailureText.MAX_LENGTH) { "the message is capped: ${long.length}" }
    check(!text(tlsFailure(IOException("Bearer s3cr3t")), TlsTrust.SYSTEM).contains("s3cr3t")) { "a TLS message from the peer is never copied" }

    // The registry: a failed attempt sets the message, a success clears it, and a trust change resets it.
    val dir = java.nio.file.Files.createTempDirectory("mcp-last-error").toFile()
    var failing = true
    var now = 0L
    // Like McpClient, the connection is lazy: the handshake, and so the failure, happens inside tools().
    val servers = McpServers(dir, McpMemoryVault(), { now }) { _, _, _ ->
        object : McpConnection {
            override fun tools(): List<McpClient.Tool> = if (failing) throw tlsFailure(CertificateException("unable to find valid certification path")) else emptyList()
            override fun call(name: String, arguments: com.google.gson.JsonObject): Pair<String, Boolean> = error("not called")
        }
    }.withoutBuiltin()
    val record = servers.add("nas", "https://nas.example/mcp", null)
    servers.update(record.id, true, null, null)
    check(servers.lastError(record.id) == null) { "no attempt yet: no error" }
    check(runCatching { servers.tools(record.id) }.isFailure) { "the first attempt fails" }
    check(servers.lastError(record.id)?.contains("not trusted") == true) { "the failed attempt is recorded: ${servers.lastError(record.id)}" }
    failing = false
    servers.tools(record.id, refresh = true)
    check(servers.lastError(record.id) == null) { "a successful attempt clears the message" }
    failing = true
    now += 1_000
    check(runCatching { servers.tools(record.id, refresh = true) }.isFailure && servers.lastError(record.id) != null) { "a new failure records again" }
    servers.update(record.id, null, null, null, tlsTrust = TlsTrust(TrustMode.USER_CA))
    check(servers.lastError(record.id) == null) { "a trust change resets the message" }
    check(servers.list().single().tlsTrust == TlsTrust(TrustMode.USER_CA)) { "the trust change is stored" }
    servers.remove(record.id)
    check(servers.lastError(record.id) == null) { "a removed server has no message" }

    println("MCP last-error checks passed: actionable TLS wording, fixed text without secrets, length cap, cleared on success and on trust change")
}
