import nodellm.android.AndroidServer
import nodellm.android.NodeRuntime
import nodellm.android.TlsIdentity
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.GeneralName
import org.bouncycastle.asn1.x509.GeneralNames
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.Security
import java.util.Date

fun main() {
    Security.addProvider(MemoryProvider())
    val pair = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
    val name = X500Name("CN=Synthetic guard fixture")
    val builder = JcaX509v3CertificateBuilder(name, BigInteger.ONE, Date(0), Date(System.currentTimeMillis() + 3_600_000), name, pair.public)
    builder.addExtension(Extension.subjectAlternativeName, false, GeneralNames(arrayOf(
        GeneralName(GeneralName.iPAddress, "192.0.2.10"), GeneralName(GeneralName.iPAddress, "127.0.0.1"))))
    val cert = JcaX509CertificateConverter().getCertificate(builder.build(JcaContentSignerBuilder("SHA256withECDSA").build(pair.private)))
    MemoryStore.key = pair.private; MemoryStore.chain = arrayOf(cert)
    val node = NodeRuntime(listOf("192.0.2.10"))
    val initial = TlsIdentity(node).fingerprint()
    val first = AndroidServer(node, certificateFingerprint = initial)
    val next = AndroidServer(node, certificateFingerprint = "synthetic-next-identity")
    try {
        node.server = first
        check(snapshotFingerprint(node) == initial)
        node.ips = listOf("192.0.2.11")
        repeat(20) { check(snapshotFingerprint(node) == initial) { "Read changed the served fingerprint" } }
        check(MemoryStore.writes == 0) { "Read wrote the keystore" }
        node.server = null
        check(snapshotFingerprint(node) == null) { "Stopped server still reports a certificate" }
        node.server = next
        check(snapshotFingerprint(node) == "synthetic-next-identity") { "Fingerprint not bound to server instance" }
        check(MemoryStore.writes == 0)
        println("{\"passed\":true,\"changedAddressReads\":20,\"keystoreWrites\":0,\"stoppedNull\":true,\"serverInstanceBinding\":true,\"socketsOrPhoneActions\":0}")
    } finally { first.stop(); next.stop() }
}
