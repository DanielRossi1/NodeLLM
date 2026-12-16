package nodellm.gateway

/**
 * The Android services the owner can bridge into the built-in tools, read-only. Each one is OFF until the owner switches it on,
 * and its tool is not offered to the model while it is off. [wireName] is the key in builtin.json and in the admin API.
 */
enum class BuiltinService(val wireName: String, val label: String, val description: String, val offText: String) {
    CALENDAR("calendar", "Calendar", "Reads event titles, times and locations from the calendars on this phone.",
        "Calendar access is off. The owner can turn it on in Administration > MCP > Built-in tools."),
    CONTACTS("contacts", "Contacts", "Looks up contact names with their phone numbers and email addresses.",
        "Contacts access is off. The owner can turn it on in Administration > MCP > Built-in tools."),
    LOCATION("location", "Location", "Reads the last known position, rounded to about 1 km. It never tracks the phone.",
        "Location access is off. The owner can turn it on in Administration > MCP > Built-in tools."),
    NETWORK("network", "Network status", "Reports whether the phone is on Wi-Fi or mobile data. It sends no network requests.",
        "Network status access is off. The owner can turn it on in Administration > MCP > Built-in tools.");

    companion object {
        fun named(wireName: String): BuiltinService? = entries.find { it.wireName == wireName }
    }
}

/** Raised by a service source when Android does not grant the service's permission at read time. The model is told, not crashed. */
class ServicePermissionDenied : RuntimeException("Android permission not granted.")

/** Whether Android grants a service's runtime permission now. Read on every page load and before every read. */
interface ServicePermissions {
    fun granted(service: BuiltinService): Boolean

    companion object {
        val NONE: ServicePermissions = object : ServicePermissions { override fun granted(service: BuiltinService) = false }
    }
}

/**
 * The Android side of every service bridge. Each source throws [ServicePermissionDenied] when its permission is missing.
 * Hosts without a phone use [NONE]: every read is denied, so no data can leave.
 */
data class ServiceSources(val calendar: CalendarSource, val contacts: ContactsSource, val location: LocationSource,
                          val network: NetworkSource, val permissions: ServicePermissions) {
    companion object {
        val NONE = ServiceSources(
            calendar = object : CalendarSource { override fun upcoming(fromMillis: Long, toMillis: Long, maximum: Int): List<CalendarEvent> = throw ServicePermissionDenied() },
            contacts = object : ContactsSource { override fun search(query: String, maximum: Int): List<Contact> = throw ServicePermissionDenied() },
            location = object : LocationSource { override fun lastKnown(): LocationFix? = throw ServicePermissionDenied() },
            network = object : NetworkSource { override fun read(): NetworkState = throw ServicePermissionDenied() },
            permissions = ServicePermissions.NONE)
    }
}
