package android.net

/** Host stand-ins for the connectivity queries in NetworkStatus; the network is configured by the check. */
class Network
class NetworkCapabilities {
    companion object { const val NET_CAPABILITY_INTERNET = 12; const val NET_CAPABILITY_VALIDATED = 16 }
    fun hasCapability(capability: Int): Boolean = capability == NET_CAPABILITY_INTERNET
}
class ConnectivityManager(var online: Boolean = true) {
    open class NetworkCallback { open fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {} }
    fun registerDefaultNetworkCallback(callback: NetworkCallback) {}
    val activeNetwork: Network? get() = if (online) Network() else null
    fun getNetworkCapabilities(network: Network): NetworkCapabilities? = NetworkCapabilities()
}
