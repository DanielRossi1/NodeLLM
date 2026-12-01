package nodellm.android

import java.net.URL
import java.security.KeyStore
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory

object HttpsSmoke {
    fun check(node: NodeRuntime): Map<String, Any> {
        val identity = TlsIdentity(node)
        check(identity.certificate.publicKey.algorithm == "EC")
        check(identity.fingerprint() == TlsIdentity(node).fingerprint()) { "TLS identity changed unexpectedly" }
        val trust = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null); setCertificateEntry("node", identity.certificate)
        }
        val manager = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(trust) }
        val tls = SSLContext.getInstance("TLS").apply { init(null, manager.trustManagers, null) }
        val key = node.keys.issue(node.master, nodellm.core.Channel.NATIVE, "https-smoke", nodellm.core.Scopes.user)
        val port = node.server!!.listeningPort
        fun request(path: String, authorized: Boolean = true, method: String = "GET", body: String? = null): Int {
            val connection = URL("https://127.0.0.1:$port$path").openConnection() as HttpsURLConnection
            connection.sslSocketFactory = tls.socketFactory
            connection.connectTimeout = 5000; connection.readTimeout = 5000
            connection.requestMethod = method
            if (authorized) connection.setRequestProperty("Authorization", "Bearer ${key.secret}")
            try {
                if (body != null) {
                    connection.doOutput = true
                    connection.setRequestProperty("Content-Type", "application/json")
                    connection.outputStream.use { it.write(body.toByteArray()) }
                }
                return connection.responseCode
            } finally { connection.disconnect() }
        }
        try {
        check(request("/") == 200)
        check(request("/api/session", false) == 401)
        check(request("/api/session") == 200)
        check(request("/api/capabilities") == 200)
        check(request("/api/status") == 403)
        check(request("/api/admin/clients") == 403)
        check(request("/api/admin/queue") == 403)
        check(request("/api/admin") == 403)
        check(request("/api/jobs", method = "POST", body = "{}") == 400)
        if (node.engine.models.isEmpty())
            check(request("/api/jobs", method = "POST", body = "{\"prompt\":\"Test\"}") == 503)
        return mapOf("port" to port, "certificateVerified" to true,
            "userAuthentication" to true, "adminRejected" to true, "status" to node.status, "clientStatusDenied" to true, "clientManagementDenied" to true)
        } finally {
            node.keys.revoke(node.master, nodellm.core.Channel.NATIVE, key.id)
            node.keys.forget(node.master, nodellm.core.Channel.NATIVE, key.id)
        }
    }
}
