package nodellm.core

import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.TextStyle
import java.util.Locale

/**
 * Node-local clock for the prompt. The date sits in the system prompt, so it changes once a day and the prefix stays
 * cacheable; the time is a note after the history in the latest user turn, so earlier turns are never edited.
 * Clients get the node's time too: the phone is the only clock of this node, and the note says so.
 */
object NowContext {
    /** One sentence in the system line, so it costs nothing per turn: the user's language and style for dates and times, ISO only where a machine reads them. */
    const val FORMAT_GUIDANCE = "Dates and times match the user's language, 24h (16 December 2026, 09:05); zone only if it matters; ISO only in code or if asked."
    fun systemLine(now: ZonedDateTime): String {
        val weekday = now.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)
        return "Current date: ${now.toLocalDate()} ($weekday), time zone ${now.zone}. The date is the node's local date. $FORMAT_GUIDANCE"
    }
    /** The node's clock in the turn, with its UTC offset and the UTC time, so the model can answer a UTC question without a tool. */
    fun turnNote(now: ZonedDateTime): String {
        val utc = now.withZoneSameInstant(ZoneOffset.UTC)
        return "The node's local time is %02d:%02d (%s, %s; UTC %02d:%02d). %s".format(Locale.ROOT, now.hour, now.minute, now.zone,
            offsetLabel(now.offset), utc.hour, utc.minute, TurnTail.LANGUAGE)
    }
    /** "UTC+01:00", "UTC-03:30" or "UTC+00:00": the offset in hours and minutes, sign always shown. */
    internal fun offsetLabel(offset: ZoneOffset): String {
        val minutes = Math.abs(offset.totalSeconds) / 60
        return "UTC%s%02d:%02d".format(Locale.ROOT, if (offset.totalSeconds < 0) "-" else "+", minutes / 60, minutes % 60)
    }
}
