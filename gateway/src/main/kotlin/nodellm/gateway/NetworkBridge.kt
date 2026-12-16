package nodellm.gateway

/** The active connection: [connected] false means no usable network; null fields are unknown. */
data class NetworkState(val connected: Boolean, val transport: String?, val metered: Boolean?, val validated: Boolean?)

/** The active network's state, read from the system without sending anything. */
interface NetworkSource {
    fun read(): NetworkState
}

/** The network_status tool: connection type, metered flag and whether internet access was verified. */
internal object NetworkBridge {
    fun tool(source: NetworkSource) = BuiltinTool("network_status",
        "Whether the phone is connected through Wi-Fi or mobile data, whether the connection is metered, and whether internet access is verified. Use for connectivity questions. Not for speed tests.",
        """{"type":"object","properties":{}}""", BuiltinService.NETWORK) { _ -> text(source.read()) }

    internal fun text(state: NetworkState): String {
        if (!state.connected) return "connected: no"
        return "connected: yes\ntransport: ${state.transport ?: "unknown"}\n" +
            "metered: ${yesNo(state.metered)}\ninternet access verified: ${yesNo(state.validated)}"
    }

    private fun yesNo(value: Boolean?): String = when (value) { true -> "yes"; false -> "no"; null -> "unknown" }
}
