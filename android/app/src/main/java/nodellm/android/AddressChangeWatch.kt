package nodellm.android

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.util.Log

/**
 * Calls [onChanged] when the default network appears or its addresses change, so the node's certificate can name a new local
 * address while the service runs. [onChanged] runs on the connectivity thread and must return quickly. Needs only
 * ACCESS_NETWORK_STATE, which the manifest already declares; a failure to register leaves the request-time check of
 * AllowedHosts as the trigger.
 */
class AddressChangeWatch(context: Context, private val onChanged: () -> Unit) {
    private val manager = context.getSystemService(ConnectivityManager::class.java)
    private var registered: ConnectivityManager.NetworkCallback? = null
    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = onChanged()
        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) = onChanged()
    }

    @Synchronized fun start() {
        if (registered != null) return
        runCatching { manager?.registerDefaultNetworkCallback(callback); registered = callback }
            .onFailure { Log.w("NodeLLM", "Address change watch not registered: ${it.message}") }
    }

    @Synchronized fun close() {
        registered?.let { runCatching { manager?.unregisterNetworkCallback(it) } }
        registered = null
    }
}
