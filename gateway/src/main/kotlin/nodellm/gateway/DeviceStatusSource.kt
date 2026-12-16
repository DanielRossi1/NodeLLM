package nodellm.gateway

/** Battery and app-storage readings for the device_status tool. A null field is unknown: it is never guessed. */
interface DeviceStatusSource {
    fun read(): DeviceStatus

    companion object {
        /** For hosts without a device: every field is unknown. */
        val NONE: DeviceStatusSource = object : DeviceStatusSource { override fun read() = DeviceStatus(null, null, null, null) }
    }
}

data class DeviceStatus(val batteryPercent: Int?, val charging: Boolean?, val freeStorageBytes: Long?, val totalStorageBytes: Long?)
