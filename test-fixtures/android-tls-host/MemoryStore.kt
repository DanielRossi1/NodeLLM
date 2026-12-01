import java.io.InputStream
import java.io.OutputStream
import java.security.Key
import java.security.KeyStoreSpi
import java.security.PrivateKey
import java.security.Provider
import java.security.cert.Certificate
import java.util.Collections
import java.util.Date

/** In-memory provider: AndroidKeyStore API boundary only; not Android/Conscrypt. */
class MemoryProvider : Provider("TlsReviewMemory", 1.0, "Host fixture, no persistent key store") {
    init { put("KeyStore.AndroidKeyStore", MemoryStore::class.java.name) }
}
class MemoryStore : KeyStoreSpi() {
    companion object {
        lateinit var key: PrivateKey
        lateinit var chain: Array<Certificate>
        var writes = 0
        const val ALIAS = "nodellm-tls-ec-v2"
    }
    override fun engineGetKey(alias: String, password: CharArray?) = key
    override fun engineGetCertificateChain(alias: String) = chain.clone()
    override fun engineGetCertificate(alias: String) = chain[0]
    override fun engineGetCreationDate(alias: String) = Date(0)
    override fun engineSetKeyEntry(alias: String, key: Key, password: CharArray?, chain: Array<out Certificate>) {
        check(alias == ALIAS && key === MemoryStore.key)
        MemoryStore.chain = chain.map { it }.toTypedArray(); writes++
    }
    override fun engineSetKeyEntry(alias: String, key: ByteArray, chain: Array<out Certificate>) = error("Unexpected encoded key")
    override fun engineSetCertificateEntry(alias: String, certificate: Certificate) = error("Unexpected cert-only write")
    override fun engineDeleteEntry(alias: String) = error("Unexpected delete")
    override fun engineAliases() = Collections.enumeration(listOf(ALIAS))
    override fun engineContainsAlias(alias: String) = alias == ALIAS
    override fun engineSize() = 1
    override fun engineIsKeyEntry(alias: String) = alias == ALIAS
    override fun engineIsCertificateEntry(alias: String) = false
    override fun engineGetCertificateAlias(certificate: Certificate) = if (certificate == chain[0]) ALIAS else null
    override fun engineStore(output: OutputStream?, password: CharArray?) = error("Unexpected disk store")
    override fun engineLoad(input: InputStream?, password: CharArray?) { check(input == null) }
}
