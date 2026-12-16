package nodellm.android

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import nodellm.gateway.NetworkSource
import nodellm.gateway.NetworkState

/** The active network's transport, metered flag and validation, from ConnectivityManager. Sends no packets. */
internal class AndroidNetworkSource(private val context: Context) : NetworkSource {
    override fun read(): NetworkState {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val network = manager.activeNetwork ?: return NetworkState(false, null, null, null)
        val capabilities = manager.getNetworkCapabilities(network)
        return NetworkState(true, transport(capabilities), manager.isActiveNetworkMetered,
            capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))
    }

    private fun transport(capabilities: NetworkCapabilities?): String? = when {
        capabilities == null -> null
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobile data"
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
        else -> "other"
    }
}
