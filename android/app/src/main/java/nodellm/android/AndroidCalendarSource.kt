package nodellm.android

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.CalendarContract
import nodellm.gateway.BuiltinService
import nodellm.gateway.CalendarEvent
import nodellm.gateway.CalendarSource

/** Expanded event instances (recurring events included) from CalendarContract.Instances, earliest first. Reads only. */
internal class AndroidCalendarSource(private val context: Context, private val permissions: AndroidServicePermissions) : CalendarSource {
    override fun upcoming(fromMillis: Long, toMillis: Long, maximum: Int): List<CalendarEvent> = permissions.guarded(BuiltinService.CALENDAR) {
        val window = ContentUris.appendId(ContentUris.appendId(CalendarContract.Instances.CONTENT_URI.buildUpon(), fromMillis), toMillis).build()
        val events = mutableListOf<CalendarEvent>()
        context.contentResolver.query(window, arrayOf(CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END, CalendarContract.Instances.EVENT_LOCATION), null, null,
            "${CalendarContract.Instances.BEGIN} ASC")?.use { cursor ->
            while (events.size < maximum && cursor.moveToNext()) {
                events += CalendarEvent(cursor.getString(0).orEmpty(), cursor.getLong(1), cursor.getLong(2), cursor.getString(3))
            }
        }
        events
    }
}
