package nodellm.android

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Log

/**
 * Calls [onValidated] whenever the default network reports a validated internet connection. The callback only needs
 * ACCESS_NETWORK_STATE, which the manifest already declares. [onValidated] runs on the connectivity thread, so it must return quickly.
 */
class DownloadNetworkWatch(context: Context, private val onValidated: () -> Unit) {
    private val manager = context.getSystemService(ConnectivityManager::class.java)
    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            if (capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) onValidated()
        }
    }

    /** Registers once for the process lifetime; a failure leaves downloads paused until the user resumes them. */
    fun start() {
        runCatching { manager?.registerDefaultNetworkCallback(callback) }
            .onFailure { Log.w("NodeLLM", "Download network watch not registered: ${it.message}") }
    }
}
