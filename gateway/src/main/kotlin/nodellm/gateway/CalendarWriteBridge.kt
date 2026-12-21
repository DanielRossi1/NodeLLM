package nodellm.gateway

import com.google.gson.JsonObject
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeParseException
import java.time.temporal.ChronoUnit

/**
 * One event to add. Timed events have epoch-millisecond start and end. An all-day event starts at UTC midnight of its first
 * day and ends at UTC midnight after its last day (end exclusive), so [endMillis] is always after [startMillis].
 */
data class NewCalendarEvent(val title: String, val startMillis: Long, val endMillis: Long, val allDay: Boolean,
                            val location: String?, val description: String?)

/** What the calendar provider stored: the event as written, and the name of the calendar it went into when known. */
data class CreatedCalendarEvent(val title: String, val startMillis: Long, val endMillis: Long, val allDay: Boolean, val calendarName: String?)

/**
 * Adds one event to a writable calendar of the phone. Throws [ServicePermissionDenied] without the calendar permissions and
 * [ServiceUnavailable] when the phone has no calendar that accepts new events.
 */
interface CalendarWriteSource {
    fun add(event: NewCalendarEvent): CreatedCalendarEvent

    companion object {
        /** Placeholder until a platform implements the source; every call answers that the device cannot provide it. */
        val UNIMPLEMENTED: CalendarWriteSource = object : CalendarWriteSource {
            override fun add(event: NewCalendarEvent): CreatedCalendarEvent = throw ServiceUnavailable(NOT_IMPLEMENTED_ON_PLATFORM)
        }
    }
}

/**
 * The calendar_add_event tool. It changes the calendar, so mcp.call asks the master for every call. Times are ISO-8601:
 * with an offset, or local to the phone without one. Bounds: title 200, location 200, notes 1000 characters; at most 30 days.
 */
internal object CalendarWriteBridge {
    const val MAX_TITLE = 200
    const val MAX_LOCATION = 200
    const val MAX_DESCRIPTION = 1_000
    const val MAX_SPAN_DAYS = 30
    const val DEFAULT_DURATION_MINUTES = 60
    private const val MAX_TEXT_TIME = 40
    private const val MINUTE_MILLIS = 60_000L
    private const val MAX_SPAN_MINUTES = MAX_SPAN_DAYS * 24 * 60

    fun tool(source: CalendarWriteSource, zone: ZoneId = ZoneId.systemDefault()) = BuiltinTool("calendar_add_event",
        "Adds one event to the phone's calendar. The master approves each call. Use when asked to schedule or add an event. Not for reading or changing events.",
        """{"type":"object","properties":{"title":{"type":"string","description":"Event title, up to 200 characters"},""" +
            """"start":{"type":"string","description":"Start as 2026-12-20T09:00 (phone time zone) or with an offset; for all_day a date, 2026-12-20"},""" +
            """"end":{"type":"string","description":"End in the same form as start; for all_day the last day as a date"},""" +
            """"duration_minutes":{"type":"integer","minimum":1,"maximum":$MAX_SPAN_MINUTES,"description":"Length instead of end (give one of them); default 60 minutes"},""" +
            """"location":{"type":"string","description":"Place, up to 200 characters"},""" +
            """"description":{"type":"string","description":"Notes, up to 1000 characters"},""" +
            """"all_day":{"type":"boolean","description":"true for an all-day event; default false"}},""" +
            """"required":["title","start"]}""",
        BuiltinService.CALENDAR_WRITE) { arguments ->
        text(source.add(event(arguments, zone)), zone)
    }

    /** Reads and checks the arguments; every refusal is an IllegalArgumentException with a message the model can act on. */
    internal fun event(arguments: JsonObject, zone: ZoneId): NewCalendarEvent {
        val title = BuiltinToolSet.string(arguments, "title", MAX_TITLE)
        require(title.isNotBlank()) { "title must not be blank" }
        val allDay = BuiltinToolSet.boolean(arguments, "all_day", false)
        val start = BuiltinToolSet.string(arguments, "start", MAX_TEXT_TIME)
        val end = BuiltinToolSet.optionalString(arguments, "end", MAX_TEXT_TIME)
        val duration = if (arguments.has("duration_minutes")) BuiltinToolSet.integer(arguments, "duration_minutes", 1, 1..MAX_SPAN_MINUTES) else null
        val location = BuiltinToolSet.optionalString(arguments, "location", MAX_LOCATION)
        val description = BuiltinToolSet.optionalString(arguments, "description", MAX_DESCRIPTION)
        return if (allDay) allDayEvent(title, start, end, duration, location, description)
        else timedEvent(title, start, end, duration, zone, location, description)
    }

    private fun allDayEvent(title: String, start: String, end: String?, duration: Int?, location: String?, description: String?): NewCalendarEvent {
        require(duration == null) { "duration_minutes is not used for all-day events; give end as a date" }
        val first = date(start, "start")
        val last = end?.let { date(it, "end") } ?: first
        require(!last.isBefore(first)) { "end must not be before start" }
        require(ChronoUnit.DAYS.between(first, last) < MAX_SPAN_DAYS) { "an all-day event lasts at most $MAX_SPAN_DAYS days" }
        return NewCalendarEvent(title, first.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
            last.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(), true, location, description)
    }

    private fun timedEvent(title: String, start: String, end: String?, duration: Int?, zone: ZoneId, location: String?, description: String?): NewCalendarEvent {
        val startMillis = instant(start, zone, "start")
        val endMillis = if (end != null) instant(end, zone, "end") else startMillis + (duration ?: DEFAULT_DURATION_MINUTES) * MINUTE_MILLIS
        // Models often give both; they are accepted when they agree and refused when they do not.
        require(end == null || duration == null || endMillis - startMillis == duration * MINUTE_MILLIS) { "end and duration_minutes disagree; give only one of them" }
        require(endMillis > startMillis) { "end must be after start" }
        require(endMillis - startMillis <= MAX_SPAN_MINUTES * MINUTE_MILLIS) { "an event lasts at most $MAX_SPAN_DAYS days" }
        return NewCalendarEvent(title, startMillis, endMillis, false, location, description)
    }

    internal fun instant(text: String, zone: ZoneId, field: String): Long = try {
        OffsetDateTime.parse(text).toInstant().toEpochMilli()
    } catch (_: DateTimeParseException) {
        try { LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli() }
        catch (_: DateTimeParseException) { throw IllegalArgumentException("$field must be a date and time, such as 2026-12-20T09:00 or 2026-12-20T09:00+01:00") }
    }

    private fun date(text: String, field: String): LocalDate = try { LocalDate.parse(text) }
    catch (_: DateTimeParseException) { throw IllegalArgumentException("$field must be a date, such as 2026-12-20, for an all-day event") }

    /** The summary the model reads back: what was stored, in the phone's zone, with no claim beyond the provider's answer. */
    internal fun text(created: CreatedCalendarEvent, zone: ZoneId): String {
        val span = if (created.allDay) {
            val first = CalendarBridge.at(created.startMillis, ZoneOffset.UTC).take(10)
            val last = CalendarBridge.at(created.endMillis - 1, ZoneOffset.UTC).take(10)
            if (first == last) "all day on $first" else "all day from $first to $last"
        } else "from ${CalendarBridge.at(created.startMillis, zone)} to ${CalendarBridge.at(created.endMillis, zone)}"
        val calendar = created.calendarName?.takeIf { it.isNotBlank() }?.let { " in \"${it.take(MAX_TITLE)}\"" }.orEmpty()
        return "Added the event \"${created.title.take(MAX_TITLE)}\" $span$calendar. The calendar provider stored it."
    }
}
