package nodellm.gateway

import com.google.gson.JsonObject

/** Fake Android sources for the service bridge checks: each counts its reads, and [denied] makes it refuse like a missing permission. */
internal class FakeCalendar(var events: List<CalendarEvent> = emptyList(), var denied: Boolean = false) : CalendarSource {
    val windows = mutableListOf<Triple<Long, Long, Int>>()
    override fun upcoming(fromMillis: Long, toMillis: Long, maximum: Int): List<CalendarEvent> {
        windows += Triple(fromMillis, toMillis, maximum)
        if (denied) throw ServicePermissionDenied()
        return events
    }
}

internal class FakeContacts(var contacts: List<Contact> = emptyList(), var denied: Boolean = false) : ContactsSource {
    var reads = 0
    override fun search(query: String, maximum: Int): List<Contact> {
        reads++
        if (denied) throw ServicePermissionDenied()
        return contacts.take(maximum)
    }
}

internal class FakeLocation(var fix: LocationFix? = null, var denied: Boolean = false) : LocationSource {
    var reads = 0
    override fun lastKnown(): LocationFix? { reads++; if (denied) throw ServicePermissionDenied(); return fix }
}

internal class FakeNetwork(var state: NetworkState = NetworkState(true, "Wi-Fi", false, true), var denied: Boolean = false) : NetworkSource {
    var reads = 0
    override fun read(): NetworkState { reads++; if (denied) throw ServicePermissionDenied(); return state }
}

/** Permissions that can change during a check, as when the owner revokes one in system settings. */
internal class FakePermissions(vararg granted: BuiltinService) : ServicePermissions {
    val granted: MutableSet<BuiltinService> = granted.toMutableSet()
    override fun granted(service: BuiltinService): Boolean = service in granted
}

/** A registry whose four service sources are the fakes above, with [permissions] shared by the registry and the sources' owner. */
internal class FakeServices(val calendar: FakeCalendar = FakeCalendar(), val contacts: FakeContacts = FakeContacts(),
                            val location: FakeLocation = FakeLocation(), val network: FakeNetwork = FakeNetwork(),
                            val permissions: FakePermissions = FakePermissions()) {
    val sources get() = ServiceSources(calendar, contacts, location, network, permissions)
    fun tools(clock: () -> Long = { 1_700_000_000_000L }) = BuiltinTools.standard(clock, sources = sources)
}

internal fun argumentsWith(vararg pairs: Pair<String, Any>): JsonObject = JsonObject().apply {
    pairs.forEach { (key, value) -> when (value) { is Number -> addProperty(key, value); else -> addProperty(key, value.toString()) } }
}
