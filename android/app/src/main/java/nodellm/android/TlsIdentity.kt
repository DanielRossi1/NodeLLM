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
import java.util.Date
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext

class TlsIdentity(private val node: NodeRuntime) {
    private val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private val alias = "nodellm-tls-ec-v2"
    private val ips = (node.addresses() + "127.0.0.1").distinct()
    val certificate: X509Certificate

    init {
        if (!store.containsAlias(alias)) {
            val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore")
            generator.initialize(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                // Conscrypt signs precomputed TLS digests with NONEwithECDSA.
                .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256).build())
            generator.generateKeyPair()
        }
        val existing = store.getCertificate(alias) as X509Certificate
        val names = existing.subjectAlternativeNames?.filter { it[0] == 7 }?.map { it[1].toString() } ?: emptyList()
        certificate = if (ips.all { it in names } && existing.notAfter.time > System.currentTimeMillis()) existing else create()
    }

    private fun create(): X509Certificate {
        val now = System.currentTimeMillis()
        val privateKey = store.getKey(alias, null) as PrivateKey
        val publicKey = store.getCertificate(alias).publicKey
        val name = X500Name("CN=NodeLLM Local Node")
        val builder = JcaX509v3CertificateBuilder(name, BigInteger(128, SecureRandom()),
            Date(now - 300_000), Date(now + 365L * 24 * 60 * 60 * 1000), name, publicKey)
        val names = ips.map { GeneralName(GeneralName.iPAddress, it) } +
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
        val certificate = JcaX509CertificateConverter().getCertificate(builder.build(signer))
        store.setKeyEntry(alias, privateKey, null, arrayOf(certificate))
        return certificate
    }

    fun context(): SSLContext {
        val manager = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        manager.init(store, null)
        return SSLContext.getInstance("TLS").apply { init(manager.keyManagers, null, SecureRandom()) }
    }

    fun fingerprint(): String = MessageDigest.getInstance("SHA-256").digest(certificate.encoded)
        .joinToString(":") { "%02X".format(it.toInt() and 255) }
}
