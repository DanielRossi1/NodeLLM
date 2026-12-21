package nodellm.android

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.*
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.ContentSigner
import org.bouncycastle.operator.DefaultSignatureAlgorithmIdentifierFinder
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.*
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.net.ServerSocket
import java.util.Date
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLServerSocketFactory
import fi.iki.elonen.NanoHTTPD
import nodellm.gateway.RenewableTlsIdentity
import nodellm.gateway.TlsCertificateRenewal
import nodellm.gateway.TlsParameters

/**
 * The node's self-signed identity. The private key never leaves the keystore; the certificate is replaced while the node runs
 * ([renew]) and the server's SSL context serves the new one to the next handshake, so nothing restarts.
 */
class TlsIdentity(private val node: NodeRuntime) : RenewableTlsIdentity {
    private val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private val alias = "nodellm-tls-ec-v2"
    private val ips = (node.addresses() + "127.0.0.1").distinct()
    @Volatile var certificate: X509Certificate
        private set
    private val keys: ReloadableKeyManager

    init {
        if (!store.containsAlias(alias)) {
            val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore")
            generator.initialize(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                // Conscrypt signs precomputed TLS digests with NONEwithECDSA.
                .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256).build())
            generator.generateKeyPair()
        }
        val existing = store.getCertificate(alias) as? X509Certificate
        val names = existing?.subjectAlternativeNames?.filter { it[0] == 7 }?.map { it[1].toString() } ?: emptyList()
        certificate = if (existing != null && TlsCertificateRenewal.reusable(names, existing.notAfter.time, ips, System.currentTimeMillis())) existing
            else build(TlsCertificateRenewal.namesForNew(names, ips)).also { persist(it) }
        keys = ReloadableKeyManager(ServerKeyMaterial(store.getKey(alias, null) as PrivateKey, arrayOf(certificate)))
    }

    override fun addressNames(): List<String> =
        certificate.subjectAlternativeNames?.filter { it[0] == 7 }?.map { it[1].toString() } ?: emptyList()

    override fun notAfterMillis(): Long = certificate.notAfter.time

    /**
     * Replaces the certificate for the same key. The new certificate is built in memory first and stored in one keystore call, so a
     * failure leaves the old identity stored and served; only after the store succeeds do new handshakes get the new certificate.
     * Established connections keep their session. Cached sessions are dropped so that no client resumes into the old certificate.
     */
    @Synchronized override fun renew(addressNames: List<String>): String {
        val replacement = build(addressNames)
        persist(replacement)
        certificate = replacement
        keys.replace(ServerKeyMaterial(store.getKey(alias, null) as PrivateKey, arrayOf(replacement)))
        runCatching { sslContext.serverSessionContext.let { sessions -> sessions.ids.toList().forEach { sessions.getSession(it)?.invalidate() } } }
        return fingerprint()
    }

    private fun persist(certificate: X509Certificate) {
        store.setKeyEntry(alias, store.getKey(alias, null) as PrivateKey, null, arrayOf(certificate))
    }

    /** [addressNames] are the IP addresses the certificate names: the current ones and those of the certificate it replaces. */
    private fun build(addressNames: List<String>): X509Certificate {
        val now = System.currentTimeMillis()
        val privateKey = store.getKey(alias, null) as PrivateKey
        val publicKey = store.getCertificate(alias).publicKey
        val name = X500Name("CN=NodeLLM Local Node")
        val builder = JcaX509v3CertificateBuilder(name, BigInteger(128, SecureRandom()),
            Date(now - 300_000), Date(now + 365L * 24 * 60 * 60 * 1000), name, publicKey)
        val names = addressNames.map { GeneralName(GeneralName.iPAddress, it) } +
            GeneralName(GeneralName.dNSName, "localhost")
        builder.addExtension(Extension.subjectAlternativeName, false, GeneralNames(names.toTypedArray()))
        builder.addExtension(Extension.basicConstraints, true, BasicConstraints(false))
        builder.addExtension(Extension.keyUsage, true, KeyUsage(KeyUsage.digitalSignature))
        builder.addExtension(Extension.extendedKeyUsage, false, ExtendedKeyUsage(KeyPurposeId.id_kp_serverAuth))
        val output = ByteArrayOutputStream()
        val signer = object : ContentSigner {
            override fun getAlgorithmIdentifier() = DefaultSignatureAlgorithmIdentifierFinder().find("SHA256withECDSA")
            override fun getOutputStream() = output
            override fun getSignature(): ByteArray = Signature.getInstance("SHA256withECDSA").run {
                initSign(privateKey); update(output.toByteArray()); sign()
            }
        }
        return JcaX509CertificateConverter().getCertificate(builder.build(signer))
    }

    private val sslContext: SSLContext by lazy { SSLContext.getInstance("TLS").apply { init(arrayOf(keys), null, SecureRandom()) } }

    /** One context for the life of the server: its key manager follows [renew]. */
    fun context(): SSLContext = sslContext

    /** HTTPS server sockets with pinned protocols and ciphers (see [TlsParameters]); replaces NanoHTTPD's makeSecure path. */
    fun serverSocketFactory(): NanoHTTPD.ServerSocketFactory = PinnedTlsServerSocketFactory(context().serverSocketFactory)

    fun fingerprint(): String = MessageDigest.getInstance("SHA-256").digest(certificate.encoded)
        .joinToString(":") { "%02X".format(it.toInt() and 255) }
}

/** Creates server sockets with selected TLS protocols/ciphers, server mode only, no client authentication. */
class PinnedTlsServerSocketFactory(private val delegate: SSLServerSocketFactory) : NanoHTTPD.ServerSocketFactory {
    override fun create(): ServerSocket {
        val socket = delegate.createServerSocket() as SSLServerSocket
        socket.enabledProtocols = TlsParameters.protocols(socket.supportedProtocols)
        TlsParameters.ciphers(socket.supportedCipherSuites).takeIf { it.isNotEmpty() }?.let { socket.enabledCipherSuites = it }
        socket.useClientMode = false; socket.wantClientAuth = false; socket.needClientAuth = false
        return socket
    }
}
