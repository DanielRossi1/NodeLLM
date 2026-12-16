package nodellm.gateway

/** Preview documents have opaque origins; the embedding page also restricts every frame navigation to self. */
internal object SandboxAssets {
    const val path = "/sandbox-frame.html"
    val headers = mapOf("Cache-Control" to "no-store", "X-Content-Type-Options" to "nosniff",
        "Referrer-Policy" to "no-referrer", "Permissions-Policy" to "camera=(), microphone=(), geolocation=(), payment=(), usb=()",
        "Content-Security-Policy" to "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; img-src data:; font-src data:; " +
            "connect-src 'none'; frame-src 'none'; worker-src 'none'; object-src 'none'; base-uri 'none'; form-action 'none'; " +
            "frame-ancestors 'self'; sandbox allow-scripts")
}
