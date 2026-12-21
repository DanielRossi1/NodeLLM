package nodellm.gateway

import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** One event of the phone's calendars, as the source reads it. Times are epoch milliseconds. */
data class CalendarEvent(val title: String, val startMillis: Long, val endMillis: Long, val location: String?)

/** Events that overlap [fromMillis, toMillis), earliest first, at most [maximum]. */
interface CalendarSource {
    fun upcoming(fromMillis: Long, toMillis: Long, maximum: Int): List<CalendarEvent>
}

/** The calendar_events tool: read-only, at most 20 events in the next 1 to 14 days, titles and locations cut to 120 characters. */
internal object CalendarBridge {
    const val MAX_DAYS = 14
    const val DEFAULT_DAYS = 7
    const val MAX_EVENTS = 20
    private const val TEXT_CHARACTERS = 120
    private const val DAY_MILLIS = 86_400_000L
    private val FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm xxx", Locale.ROOT)

    fun tool(source: CalendarSource, clock: () -> Long, zone: ZoneId = ZoneId.systemDefault()) = BuiltinTool("calendar_events",
        "Upcoming events from this phone's calendars: title, start, end, location. Use for agenda or schedule questions. Not for creating or changing events.",
        """{"type":"object","properties":{"days":{"type":"integer","minimum":1,"maximum":$MAX_DAYS,"description":"Days ahead to read, 1 to 14; default 7"}}}""",
        BuiltinService.CALENDAR) { arguments ->
        val days = BuiltinToolSet.integer(arguments, "days", DEFAULT_DAYS, 1..MAX_DAYS)
        val start = clock()
        val events = source.upcoming(start, start + days * DAY_MILLIS, MAX_EVENTS)
        text(events, days, zone)
    }

    internal fun text(events: List<CalendarEvent>, days: Int, zone: ZoneId): String {
        if (events.isEmpty()) return "No calendar events in the next $days days."
        val lines = events.take(MAX_EVENTS).map { event ->
            val location = event.location?.takeIf { it.isNotBlank() }?.let { " | location: ${it.take(TEXT_CHARACTERS)}" }.orEmpty()
            "- ${event.title.take(TEXT_CHARACTERS).ifBlank { "(no title)" }} | start: ${at(event.startMillis, zone)} | end: ${at(event.endMillis, zone)}$location"
        }
        return "Calendar events in the next $days days (${lines.size}, at most $MAX_EVENTS):\n" + lines.joinToString("\n")
    }

    internal fun at(millis: Long, zone: ZoneId): String = ZonedDateTime.ofInstant(Instant.ofEpochMilli(millis), zone).format(FORMAT)
}
