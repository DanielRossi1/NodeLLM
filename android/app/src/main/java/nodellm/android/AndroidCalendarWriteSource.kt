package nodellm.android

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import java.util.TimeZone
import nodellm.gateway.BuiltinService
import nodellm.gateway.CreatedCalendarEvent
import nodellm.gateway.NewCalendarEvent
import nodellm.gateway.CalendarWriteSource
import nodellm.gateway.ServiceUnavailable

/**
 * Inserts one event into the phone's primary writable calendar: the visible calendar with contributor access or more, the
 * primary one first where the platform reports it (API 28+). No calendar id is fixed in code. Timed events use the phone's
 * time zone; all-day events use UTC, as CalendarContract expects. Needs READ_CALENDAR to list calendars and WRITE_CALENDAR to insert.
 */
internal class AndroidCalendarWriteSource(private val context: Context, private val permissions: AndroidServicePermissions) : CalendarWriteSource {
    override fun add(event: NewCalendarEvent): CreatedCalendarEvent = permissions.guarded(BuiltinService.CALENDAR_WRITE) {
        val calendar = writableCalendar() ?: throw ServiceUnavailable("No calendar on this phone accepts new events. Add a calendar account first.")
        val values = ContentValues().apply {
            put(Events.CALENDAR_ID, calendar.id)
            put(Events.TITLE, event.title)
            put(Events.DTSTART, event.startMillis)
            put(Events.DTEND, event.endMillis)
            put(Events.ALL_DAY, if (event.allDay) 1 else 0)
            put(Events.EVENT_TIMEZONE, if (event.allDay) "UTC" else TimeZone.getDefault().id)
            event.location?.let { put(Events.EVENT_LOCATION, it) }
            event.description?.let { put(Events.DESCRIPTION, it) }
        }
        context.contentResolver.insert(Events.CONTENT_URI, values)
            ?: throw ServiceUnavailable("The calendar did not accept the event.")
        CreatedCalendarEvent(event.title, event.startMillis, event.endMillis, event.allDay, calendar.name)
    }

    private data class WritableCalendar(val id: Long, val name: String?)

    private fun writableCalendar(): WritableCalendar? {
        val order = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) "${Calendars.IS_PRIMARY} DESC, ${Calendars._ID} ASC" else "${Calendars._ID} ASC"
        return context.contentResolver.query(Calendars.CONTENT_URI, arrayOf(Calendars._ID, Calendars.CALENDAR_DISPLAY_NAME),
            "${Calendars.VISIBLE} = 1 AND ${Calendars.CALENDAR_ACCESS_LEVEL} >= ?", arrayOf(Calendars.CAL_ACCESS_CONTRIBUTOR.toString()), order)
            ?.use { cursor -> if (cursor.moveToFirst()) WritableCalendar(cursor.getLong(0), cursor.getString(1)) else null }
    }
}
