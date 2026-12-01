package nodellm.core

import java.time.ZonedDateTime
import java.time.format.TextStyle
import java.util.Locale

/**
 * Node-local clock for the prompt. The date sits in the system prompt, so it changes once a day and the prefix stays
 * cacheable; the time is a note after the history in the latest user turn, so earlier turns are never edited.
 * Clients get the node's time too: the phone is the only clock of this node, and the note says so.
 */
object NowContext {
    fun systemLine(now: ZonedDateTime): String {
        val weekday = now.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)
        return "Current date: ${now.toLocalDate()} ($weekday), time zone ${now.zone}. The date is the node's local date."
    }
    fun turnNote(now: ZonedDateTime): String = "The node's local time is %02d:%02d (%s). ${TurnTail.LANGUAGE}".format(now.hour, now.minute, now.zone)
}
