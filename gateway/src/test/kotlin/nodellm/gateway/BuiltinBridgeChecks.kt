package nodellm.gateway

import com.google.gson.JsonObject
import java.time.ZoneOffset

private val now = 1_700_000_000_000L
private const val DAY = 86_400_000L

private fun event(title: String, start: Long, location: String? = null) = CalendarEvent(title, start, start + 1_800_000L, location)

/** Host check: the four Android service bridges through the built-in connection, with fake sources. */
fun main() {
    // Definitions: short, say when to use and when not, and the four names are fixed.
    val services = FakeServices()
    val bridges = listOf("calendar_events", "contacts_search", "location_last_known", "network_status")
    val tools = services.tools { now }
    check(bridges.all { name -> tools.find(name)?.service != null }) { "each bridge names its service" }
    for (tool in tools.all().filter { it.service != null }) {
        check(tool.description.length <= 200 && tool.description.contains("Use ") && tool.description.contains("Not ")) { "${tool.name} says when to use it and when not" }
        check(tool.schema.get("type").asString == "object") { "${tool.name} has an object schema" }
    }

    // Service off: the tool is not listed and a call reads nothing; the answer is the owner's off text.
    val off = BuiltinConnection(tools)
    check(off.tools().map { it.name }.none { it in bridges }) { "off services are not listed" }
    check(off.call("calendar_events", JsonObject()) == (BuiltinService.CALENDAR.offText to true)) { "calendar off text" }
    check(off.call("contacts_search", argumentsWith("query" to "ann")) == (BuiltinService.CONTACTS.offText to true)) { "contacts off text" }
    check(off.call("location_last_known", JsonObject()) == (BuiltinService.LOCATION.offText to true)) { "location off text" }
    check(off.call("network_status", JsonObject()) == (BuiltinService.NETWORK.offText to true)) { "network off text" }
    check(services.calendar.windows.isEmpty() && services.contacts.reads == 0 && services.location.reads == 0 && services.network.reads == 0) { "an off service reads nothing" }
    check(BuiltinService.CALENDAR.offText.contains("Administration > MCP > Built-in tools")) { "off text names where to switch it on" }

    // Switched on: listed, and the handler runs.
    val on = BuiltinConnection(tools, BuiltinService.entries.toSet())
    check(bridges.all { name -> on.tools().any { it.name == name } }) { "switched-on bridges are listed" }
    check(on.call("network_status", JsonObject()) == ("connected: yes\ntransport: Wi-Fi\nmetered: no\ninternet access verified: yes" to false)) { "network text" }
    check(services.network.reads == 1) { "a switched-on bridge reads once" }

    // Permission missing: the source refuses, the call answers with the permission text and does not crash.
    services.permissions.granted.clear(); services.calendar.denied = true; services.location.denied = true
    check(on.call("calendar_events", JsonObject()) == ("Android permission not granted." to true)) { "calendar without permission" }
    check(on.call("location_last_known", JsonObject()) == ("Android permission not granted." to true)) { "location without permission" }
    services.calendar.denied = false; services.location.denied = false

    // calendar_events: default 7 days, at most 20 events, window from the clock, bounds checked.
    val calendar = FakeCalendar(events = (0 until 25).map { event("Meeting $it", now + it * 1000L) })
    val calendarOnly = BuiltinTools.standard({ now }, sources = ServiceSources(calendar, services.contacts, services.location, services.network, services.permissions))
    val calendarConnection = BuiltinConnection(calendarOnly, setOf(BuiltinService.CALENDAR))
    val first = calendarConnection.call("calendar_events", JsonObject())
    check(first.second == false && first.first.lines().size == 21) { "at most 20 events are shown (header plus 20 lines)" }
    check(first.first.startsWith("Calendar events in the next 7 days (20, at most 20):")) { "header names the count and the window" }
    check(calendar.windows.last() == Triple(now, now + 7 * DAY, 20)) { "default window is 7 days and at most 20 events are requested" }
    calendarConnection.call("calendar_events", argumentsWith("days" to 14))
    check(calendar.windows.last() == Triple(now, now + 14 * DAY, 20)) { "14 days is allowed" }
    for (bad in listOf(0, 15, -1)) check(calendarConnection.call("calendar_events", argumentsWith("days" to bad)).second) { "days $bad is refused" }
    check(calendarConnection.call("calendar_events", argumentsWith("days" to 1.5)).first == "days must be a whole number") { "a fraction is refused" }
    check(calendarConnection.call("calendar_events", argumentsWith("days" to "7")).first == "days must be a whole number") { "text days are refused" }
    check(calendarConnection.call("calendar_events", argumentsWith("days" to 4294967297L)).first.startsWith("days must be from 1 to 14")) { "a huge number is out of range, not wrapped" }
    check(CalendarBridge.text(listOf(event("x".repeat(300), now, "y".repeat(300))), 7, ZoneOffset.UTC).lines()[1].length < 400) { "titles and locations are cut" }
    check(CalendarBridge.text(emptyList(), 3, ZoneOffset.UTC) == "No calendar events in the next 3 days.") { "no events is a clear text" }
    check(CalendarBridge.text(listOf(event("", 0L)), 1, ZoneOffset.UTC).contains("(no title)")) { "an untitled event is named" }
    check(CalendarBridge.text(listOf(event("Lunch", 0L, "  ")), 1, ZoneOffset.UTC).let { !it.contains("location") }) { "a blank location is omitted" }
    check(CalendarBridge.text(listOf(event("Lunch", 0L)), 1, ZoneOffset.UTC).contains("start: 1970-01-01 00:00")) { "times are shown in the given zone" }
    check(calendarConnection.call("calendar_events", JsonObject()).first.let { it.startsWith("Calendar events") }) { "the calendar answers" }

    // contacts_search: query required and bounded, at most 10 contacts, at most 3 values each.
    val contacts = FakeContacts(contacts = (0 until 12).map { Contact("Ann $it", listOf("+39 1", "+39 2", "+39 3", "+39 4"), listOf("mail$it")) })
    val contactsOnly = BuiltinTools.standard({ now }, sources = ServiceSources(services.calendar, contacts, services.location, services.network, services.permissions))
    val contactConnection = BuiltinConnection(contactsOnly, setOf(BuiltinService.CONTACTS))
    val found = contactConnection.call("contacts_search", argumentsWith("query" to "ann"))
    check(found.second == false && found.first.lines().size == 11) { "at most 10 contacts" }
    check(found.first.lines()[1].contains("phone: +39 1, +39 2, +39 3 | email: mail0")) { "at most 3 phone numbers" }
    check(contactConnection.call("contacts_search", argumentsWith("query" to " ")).second) { "a blank query is refused" }
    check(contactConnection.call("contacts_search", argumentsWith("query" to "a".repeat(101))).second) { "a query over 100 characters is refused" }
    check(contactConnection.call("contacts_search", JsonObject()).first == "query must be text") { "a missing query is refused" }
    check(ContactsBridge.text("zed", emptyList()) == "No contact matches \"zed\".") { "no contact is a clear text" }
    check(contactConnection.call("contacts_search", argumentsWith("query" to "ann")).second == false) { "the contacts answer" }
    contacts.denied = true
    check(contactConnection.call("contacts_search", argumentsWith("query" to "ann")) == ("Android permission not granted." to true)) { "contacts denied" }

    // location_last_known: coordinates rounded half-up to 2 decimals, never the raw value.
    check(LocationBridge.rounded(45.12345) == "45.12" && LocationBridge.rounded(9.1899) == "9.19") { "two decimals" }
    check(LocationBridge.rounded(-0.005) == "-0.01" && LocationBridge.rounded(45.125) == "45.13") { "half-up rounding" }
    val fix = LocationBridge.text(LocationFix(45.46421, 9.18987, 150.7f, 12_345L))
    check(fix.contains("latitude: 45.46, longitude: 9.19") && fix.contains("accuracy: about 150 m") && fix.contains("age: 12 seconds")) { "location text" }
    check(!fix.contains("45.46421") && !fix.contains("9.18987")) { "the raw coordinates never reach the model" }
    check(LocationBridge.text(LocationFix(1.0, 2.0, null, -5L)).let { it.contains("accuracy: unknown") && it.contains("age: 0 seconds") }) { "unknown accuracy, no negative age" }
    check(LocationBridge.text(null) == "No last known location is stored on this phone.") { "no stored fix is a clear text" }
    check(runCatching { LocationBridge.text(LocationFix(91.0, 0.0, null, 0L)) }.exceptionOrNull()?.message == "The stored location is not a valid position") { "an invalid position is refused" }
    services.location.fix = LocationFix(45.46421, 9.18987, 150.7f, 12_345L)
    check(BuiltinConnection(services.tools { now }, setOf(BuiltinService.LOCATION)).call("location_last_known", JsonObject()).first.contains("latitude: 45.46")) { "the location answer through the connection" }

    // network_status: unknown fields are said to be unknown, no connection is said plainly.
    check(NetworkBridge.text(NetworkState(false, null, null, null)) == "connected: no") { "no connection" }
    check(NetworkBridge.text(NetworkState(true, null, null, null)) == "connected: yes\ntransport: unknown\nmetered: unknown\ninternet access verified: unknown") { "unknown fields" }
    check(NetworkBridge.text(NetworkState(true, "mobile data", true, false)).contains("metered: yes") && NetworkBridge.text(NetworkState(true, "mobile data", true, false)).contains("verified: no")) { "metered and unverified" }

    // A service the owner never switched on, with the Android sources absent (hosts), is refused without reading.
    val none = BuiltinConnection(BuiltinTools.standard({ now }), BuiltinService.entries.toSet())
    check(none.call("network_status", JsonObject()) == ("Android permission not granted." to true)) { "the host default denies every read" }
    println("Built-in bridge checks passed: off services read nothing, switched-on handlers with fake sources, calendar window and caps, contacts caps and query bounds, location rounding, network text, permission-missing answers")
}
