import nodellm.android.ReloadableKeyManager
import nodellm.android.ServerKeyMaterial
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.math.BigInteger
import java.net.InetAddress
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.Date
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

private fun material(name: String): ServerKeyMaterial {
    val pair = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
    val subject = X500Name("CN=$name")
    val builder = JcaX509v3CertificateBuilder(subject, BigInteger.ONE, Date(0), Date(System.currentTimeMillis() + 3_600_000), subject, pair.public)
    val cert = JcaX509CertificateConverter().getCertificate(builder.build(JcaContentSignerBuilder("SHA256withECDSA").build(pair.private)))
    return ServerKeyMaterial(pair.private, arrayOf(cert))
}

private fun fingerprint(cert: X509Certificate) = MessageDigest.getInstance("SHA-256").digest(cert.encoded).joinToString("") { "%02x".format(it) }

/** A real TLS server swaps its certificate: new handshakes get the new one, an open connection keeps working with the old session. */
fun main() {
    val first = material("first"); val second = material("second")
    val keys = ReloadableKeyManager(first)
    val server = SSLContext.getInstance("TLS").apply { init(arrayOf(keys), null, null) }
        .serverSocketFactory.createServerSocket(0, 5, InetAddress.getLoopbackAddress())
    Thread { while (!server.isClosed) try {
        val socket = server.accept() as SSLSocket
        Thread { runCatching { socket.use { while (true) { val b = it.inputStream.read(); if (b < 0) break; it.outputStream.write(b); it.outputStream.flush() } } } }.apply { isDaemon = true }.start()
    } catch (_: Exception) {} }.apply { isDaemon = true }.start()
    val trustAll = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }
    val client = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trustAll), null) }
    fun connect() = (client.socketFactory.createSocket(InetAddress.getLoopbackAddress(), server.localPort) as SSLSocket).also { it.soTimeout = 5_000; it.startHandshake() }
    fun SSLSocket.served() = fingerprint(session.peerCertificates[0] as X509Certificate)

    val inFlight = connect()
    check(inFlight.served() == fingerprint(first.chain[0])) { "the first certificate is served at first" }
    keys.replace(second)
    val fresh = connect()
    check(fresh.served() == fingerprint(second.chain[0])) { "a new connection gets the swapped certificate" }
    inFlight.outputStream.write(42); inFlight.outputStream.flush()
    check(inFlight.inputStream.read() == 42) { "the connection open during the swap keeps working" }
    check(inFlight.served() == fingerprint(first.chain[0])) { "an open connection keeps the session it negotiated" }
    fresh.close(); inFlight.close(); server.close()
    println("{\"swapPassed\":true,\"newHandshakeGetsNewCertificate\":true,\"openConnectionSurvives\":true}")
}
