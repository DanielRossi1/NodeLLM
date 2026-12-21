package nodellm.gateway

import com.google.gson.JsonParser
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.net.URI
import java.nio.file.Files

/** TLS trust setting: strict parsing, records without the field, pinned-only-on-https, and the admin fields that carry it. */
fun main() {
    val pin = "ab".repeat(32)
    fun parsed(json: String) = runCatching { TlsTrust.fromJson(JsonParser.parseString(json)) }
    check(TlsTrust.fromJson(null) == TlsTrust.SYSTEM) { "an absent field is the system setting" }
    check(parsed("""{"mode":"system"}""").getOrNull() == TlsTrust.SYSTEM) { "system parses" }
    check(parsed("""{"mode":"userCa"}""").getOrNull() == TlsTrust(TrustMode.USER_CA)) { "userCa parses" }
    check(parsed("""{"mode":"pinned","sha256":"${"AB".repeat(32)}"}""").getOrNull() == TlsTrust(TrustMode.PINNED, pin)) { "a pin is stored in lower case" }
    val refused = listOf("""{"mode":"pinned"}""", """{"mode":"pinned","sha256":"${"a".repeat(63)}"}""", """{"mode":"pinned","sha256":"${"g".repeat(64)}"}""",
        """{"mode":"pinned","sha256":"${"a".repeat(65)}"}""", """{"mode":"pinned","sha256":42}""", """{"mode":"system","sha256":"$pin"}""",
        """{"mode":"userCa","sha256":"$pin"}""", """{"mode":"SYSTEM"}""", """{"mode":"strict"}""", """{}""", """{"mode":"system","extra":1}""",
        """{"mode":null}""", "\"system\"", "null", "[]")
    refused.forEach { check(parsed(it).isFailure) { "refused: $it" } }
    check(TlsTrust.SYSTEM.view() == mapOf("mode" to "system") && TlsTrust(TrustMode.PINNED, pin).view() == mapOf("mode" to "pinned", "sha256" to pin)) { "the view shows the fingerprint only for pinned" }

    // Scheme rules: a certificate setting needs https, and a pin on plain http is refused before any connection.
    val pinned = TlsTrust(TrustMode.PINNED, pin)
    check(runCatching { McpEndpoint.requireTransport(URI("http://localhost:9/mcp"), true, false, pinned) }.isFailure) { "pinned over http is refused" }
    check(runCatching { McpEndpoint.requireTransport(URI("http://localhost:9/mcp"), true, false, TlsTrust(TrustMode.USER_CA)) }.isFailure) { "userCa over http is refused" }
    check(runCatching { McpEndpoint.requireTransport(URI("https://nas.example/mcp"), false, false, pinned) }.isSuccess) { "pinned over https is accepted" }

    // Backward compatibility: a record written before the field loads as system, and its enabled flag is kept.
    val legacy = Files.createTempDirectory("mcp-legacy").toFile()
    legacy.resolve("servers.json").writeText("""[{"id":"11111111-1111-1111-1111-111111111111","name":"legacy","url":"https://mcp.example/mcp","enabled":true,"disabledTools":[],"hasToken":false,"allowUnencrypted":false}]""")
    val legacyServer = McpServers(legacy, McpMemoryVault()).list().single()
    check(legacyServer.tlsTrust == TlsTrust.SYSTEM && legacyServer.enabled) { "a legacy record loads as system with its flags" }
    val damaged = Files.createTempDirectory("mcp-damaged").toFile()
    damaged.resolve("servers.json").writeText("""[{"id":"22222222-2222-2222-2222-222222222222","name":"bad","url":"https://mcp.example/mcp","tlsTrust":{"mode":"pinned"}}]""")
    McpServers(damaged, McpMemoryVault()).let { damagedServers ->
        check(damagedServers.list().isEmpty() && damagedServers.fileProblems().single().contains("bad has an invalid certificate setting")) {
            "a damaged trust setting is not turned into system trust: the list is ignored and the problem is reported"
        }
    }

    // Persistence and validation on write.
    val dir = Files.createTempDirectory("mcp-trust").toFile()
    val vault = McpMemoryVault()
    val servers = McpServers(dir, vault, { 0L }) { _, _, _ -> error("no connection in this check") }.withoutBuiltin()
    val http = servers.add("lan", "http://localhost:9/mcp", null, allowUnencrypted = true)
    check(runCatching { servers.update(http.id, null, null, null, tlsTrust = pinned) }.isFailure && servers.list().single().tlsTrust == TlsTrust.SYSTEM) {
        "a pin cannot be set on a plain http server, and nothing changes"
    }
    check(runCatching { servers.add("bad", "http://localhost:9/mcp", null, allowUnencrypted = true, tlsTrust = pinned) }.isFailure && servers.list().size == 1) {
        "a pinned add over http is refused"
    }
    val nas = servers.add("nas", "https://nas.example:8443/mcp", null, tlsTrust = pinned)
    check(McpServers(dir, vault).list().single { it.id == nas.id }.tlsTrust == pinned) { "the pin is stored and read back" }
    check(servers.update(nas.id, true, null, null).tlsTrust == pinned) { "an update without tlsTrust keeps the setting" }
    check(servers.update(nas.id, null, null, null, tlsTrust = TlsTrust(TrustMode.USER_CA)).tlsTrust == TlsTrust(TrustMode.USER_CA)) { "the mode changes to userCa" }
    check(dir.resolve("servers.json").readText().contains("\"mode\":\"userCa\"") && !dir.resolve("servers.json").readText().contains(pin)) {
        "the stored record uses the wire mode and no fingerprint once the mode is userCa"
    }
    check(!dir.resolve("servers.partial").exists()) { "the atomic write leaves no partial file" }

    // The admin route: accepts and returns tlsTrust, refuses malformed trust, and logs the mode change without the fingerprint.
    val routes = McpAdminRoutes(servers)
    val captured = ByteArrayOutputStream(); val previousErr = System.err
    System.setErr(PrintStream(captured, true))
    val created = try { routes.handle("POST", "/api/admin/mcp", """{"name":"lab","url":"https://lab.example/mcp","tlsTrust":{"mode":"pinned","sha256":"${pin.uppercase()}"}}""".toByteArray())!! } finally { System.setErr(previousErr) }
    check(created.status == 201 && created.body.contains("\"tlsTrust\":{\"mode\":\"pinned\",\"sha256\":\"$pin\"}")) { created.body }
    check(!captured.toString().contains(pin)) { "the log never carries the fingerprint" }
    check(routes.handle("POST", "/api/admin/mcp", """{"name":"lab2","url":"https://lab2.example/mcp","tlsTrust":{"mode":"pinned"}}""".toByteArray())!!.status == 400) { "pinned without sha256 is a 400" }
    check(routes.handle("POST", "/api/admin/mcp", """{"name":"lab3","url":"https://lab3.example/mcp","tlsTrust":{"mode":"system","trustAll":true}}""".toByteArray())!!.status == 400) { "unknown trust fields are a 400" }
    check(routes.handle("POST", "/api/admin/mcp", """{"name":"lab4","url":"https://lab4.example/mcp","tlsTrust":null}""".toByteArray())!!.status == 400) { "a null trust is a 400" }
    val id = servers.list().single { it.name == "lab" }.id
    val changed = routes.handle("PUT", "/api/admin/mcp/$id", """{"tlsTrust":{"mode":"userCa"}}""".toByteArray())!!
    check(changed.status == 200 && changed.body.contains("\"tlsTrust\":{\"mode\":\"userCa\"}") && !changed.body.contains("sha256")) { changed.body }
    check(routes.handle("PUT", "/api/admin/mcp/$id", """{"tlsTrust":{"mode":"system"},"url":"https://other.example/mcp"}""".toByteArray())!!.status == 400) { "url cannot change through the trust route" }
    val listing = routes.handle("GET", "/api/admin/mcp", byteArrayOf())!!.body
    check(listing.contains("\"tlsTrust\":{\"mode\":\"system\"}") && listing.contains("\"tlsTrust\":{\"mode\":\"userCa\"}")) { "listing shows each mode" }
    check(!listing.contains("\"tlsTrust\":{\"mode\":\"system\",\"sha256\"")) { "system never shows a fingerprint" }
    println("MCP TLS trust checks passed: strict parsing, legacy records as system, pins only on https, admin fields and mode logging")
}
