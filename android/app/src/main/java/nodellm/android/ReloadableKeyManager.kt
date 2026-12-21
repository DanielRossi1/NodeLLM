package nodellm.android

import java.net.Socket
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.X509Certificate
import javax.net.ssl.SSLEngine
import javax.net.ssl.X509ExtendedKeyManager

/** A server key and its certificate chain, always read and replaced together. */
class ServerKeyMaterial(val key: PrivateKey, val chain: Array<X509Certificate>)

/**
 * The key manager of a running TLS server whose certificate can be replaced. [replace] takes effect for the next handshake:
 * a connection that is already established keeps the session it negotiated and is never touched. An SSLContext built on this
 * manager therefore needs no restart and no new server socket when the certificate changes.
 */
class ReloadableKeyManager(initial: ServerKeyMaterial) : X509ExtendedKeyManager() {
    @Volatile private var material = initial

    fun replace(next: ServerKeyMaterial) { material = next }

    private fun aliasFor(keyType: String?): String? =
        if (keyType != null && material.chain.firstOrNull()?.publicKey?.algorithm.equals(keyType, ignoreCase = true)) ALIAS else null

    override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?) = aliasFor(keyType)
    override fun chooseEngineServerAlias(keyType: String?, issuers: Array<out Principal>?, engine: SSLEngine?) = aliasFor(keyType)
    override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = aliasFor(keyType)?.let { arrayOf(it) }
    override fun getCertificateChain(alias: String?): Array<X509Certificate>? = if (alias == ALIAS) material.chain.clone() else null
    override fun getPrivateKey(alias: String?): PrivateKey? = if (alias == ALIAS) material.key else null
    override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?): String? = null
    override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null

    private companion object { const val ALIAS = "node" }
}
