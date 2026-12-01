package nodellm.gateway

fun main() {
    val normal = WebAssets.headersFor("/")
    check(normal == WebAssets.securityHeaders && WebAssets.headersFor("/api/admin/node") == normal)
    val mainPolicy = normal.getValue("Content-Security-Policy")
    check("script-src 'self'" in mainPolicy && "'unsafe-inline'" !in mainPolicy && "frame-src 'self'" in mainPolicy)
    val preview = WebAssets.headersFor("/sandbox-frame.html")
    check(WebAssets.files["/sandbox-frame.html"] == "sandbox-frame.html")
    val policy = preview.getValue("Content-Security-Policy")
    for (directive in listOf("default-src 'none'", "script-src 'unsafe-inline'", "connect-src 'none'", "frame-src 'none'",
        "worker-src 'none'", "object-src 'none'", "base-uri 'none'", "form-action 'none'", "frame-ancestors 'self'", "sandbox allow-scripts"))
        check(directive in policy) { "Preview policy missing $directive" }
    check("allow-same-origin" !in policy && "'unsafe-eval'" !in policy)
    check(preview["Cache-Control"] == "no-store" && preview["Referrer-Policy"] == "no-referrer")
    check("microphone=()" in preview.getValue("Permissions-Policy"))
    println("Sandbox asset headers passed: dedicated opaque preview policy, parent frame navigation restriction, ordinary pages/API unchanged")
}
