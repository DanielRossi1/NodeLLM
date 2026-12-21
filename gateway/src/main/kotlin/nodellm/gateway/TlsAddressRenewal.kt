package nodellm.gateway

import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean

/** The node's certificate as the renewal sees it. [renew] stores the new certificate and then serves it; on failure the old one stays in force. */
interface RenewableTlsIdentity {
    fun addressNames(): List<String>
    fun notAfterMillis(): Long
    /** Returns the new SHA-256 fingerprint. */
    fun renew(addressNames: List<String>): String
}

/**
 * Renews the certificate while the node runs when a local address appears that it does not name (the phone joined another network)
 * or it is about to expire. The rule is [TlsCertificateRenewal]; the swap for new connections is the identity's job. Checks requested
 * in a burst run once, on [executor], never on the caller (a connectivity callback or a request thread).
 */
class TlsAddressRenewal(
    private val identity: RenewableTlsIdentity,
    private val addresses: () -> List<String>,
    private val executor: Executor,
    private val clock: () -> Long = System::currentTimeMillis,
    private val onRenewed: (fingerprint: String) -> Unit = {},
    private val onFailed: (Exception) -> Unit = {},
) {
    private val queued = AtomicBoolean(false)

    fun requestCheck() {
        if (queued.compareAndSet(false, true)) executor.execute { queued.set(false); check() }
    }

    /** True when a new certificate is now served. An address list that cannot be read changes nothing. */
    @Synchronized fun check(): Boolean {
        val wanted = (try { addresses() } catch (_: Exception) { return false } + LOOPBACK).distinct()
        val names = identity.addressNames()
        if (TlsCertificateRenewal.reusable(names, identity.notAfterMillis(), wanted, clock())) return false
        return try {
            onRenewed(identity.renew(TlsCertificateRenewal.namesForNew(names, wanted))); true
        } catch (error: Exception) { onFailed(error); false }
    }

    private companion object { const val LOOPBACK = "127.0.0.1" }
}
