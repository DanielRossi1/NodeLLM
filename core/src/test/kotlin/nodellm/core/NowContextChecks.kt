package nodellm.core

import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime

/** The turn note carries the node's local time, its UTC offset and the UTC time, at winter and summer offsets, half-hour zones and UTC. */
fun main() {
    fun at(instant: String, zone: String): ZonedDateTime = Instant.parse(instant).atZone(ZoneId.of(zone))
    fun note(instant: String, zone: String) = NowContext.turnNote(at(instant, zone)).substringBefore(" ${TurnTail.LANGUAGE}")

    // Europe/Rome: winter UTC+01:00, summer UTC+02:00 (the spring change at 01:00 UTC on 2026-03-29 is crossed by the summer instant).
    check(note("2026-12-13T08:05:00Z", "Europe/Rome") == "The node's local time is 09:05 (Europe/Rome, UTC+01:00; UTC 08:05).") { "Rome winter: ${note("2026-12-13T08:05:00Z", "Europe/Rome")}" }
    check(note("2026-07-14T07:30:00Z", "Europe/Rome") == "The node's local time is 09:30 (Europe/Rome, UTC+02:00; UTC 07:30).") { "Rome summer: ${note("2026-07-14T07:30:00Z", "Europe/Rome")}" }
    check(note("2026-03-29T00:30:00Z", "Europe/Rome") == "The node's local time is 01:30 (Europe/Rome, UTC+01:00; UTC 00:30).") { "Rome just before the spring change: ${note("2026-03-29T00:30:00Z", "Europe/Rome")}" }
    check(note("2026-03-29T01:30:00Z", "Europe/Rome") == "The node's local time is 03:30 (Europe/Rome, UTC+02:00; UTC 01:30).") { "Rome after the spring change: ${note("2026-03-29T01:30:00Z", "Europe/Rome")}" }
    // The UTC time is the same instant in UTC, even across midnight.
    check(note("2026-12-13T23:30:00Z", "Europe/Rome").endsWith("(Europe/Rome, UTC+01:00; UTC 23:30).") && note("2026-12-13T23:30:00Z", "Europe/Rome").startsWith("The node's local time is 00:30")) { "Rome across midnight" }
    // Plain UTC and half-hour offsets, both signs.
    check(note("2026-12-13T22:34:00Z", "UTC") == "The node's local time is 22:34 (UTC, UTC+00:00; UTC 22:34).") { "UTC: ${note("2026-12-13T22:34:00Z", "UTC")}" }
    check(note("2026-12-13T04:30:00Z", "Asia/Kolkata") == "The node's local time is 10:00 (Asia/Kolkata, UTC+05:30; UTC 04:30).") { "Kolkata: ${note("2026-12-13T04:30:00Z", "Asia/Kolkata")}" }
    check(note("2026-12-13T12:35:00Z", "America/St_Johns") == "The node's local time is 09:05 (America/St_Johns, UTC-03:30; UTC 12:35).") { "St. John's: ${note("2026-12-13T12:35:00Z", "America/St_Johns")}" }
    check(NowContext.offsetLabel(ZoneOffset.ofHoursMinutes(-3, -30)) == "UTC-03:30" && NowContext.offsetLabel(ZoneOffset.UTC) == "UTC+00:00") { "offset labels keep the sign" }
    // The language rule still ends the note, and the note stays short for a prompt tail.
    check(NowContext.turnNote(at("2026-12-13T08:05:00Z", "Europe/Rome")).endsWith(" ${TurnTail.LANGUAGE}")) { "the language rule ends the note" }
    check(NowContext.turnNote(at("2026-12-13T08:05:00Z", "America/St_Johns")).length <= 150) { "the note stays short" }
    // The format guidance is one short sentence in the system line only: the turn note never repeats it, so it costs nothing per turn.
    val guidance = NowContext.FORMAT_GUIDANCE
    val systemLine = NowContext.systemLine(at("2026-12-16T08:05:00Z", "Europe/Rome"))
    check(guidance.length <= 130) { "the format guidance stays one short sentence: ${guidance.length} chars" }
    check(systemLine.indexOf(guidance) >= 0 && systemLine.indexOf(guidance) == systemLine.lastIndexOf(guidance)) { "the guidance appears once in the system line" }
    check(systemLine.endsWith(guidance)) { "the guidance closes the system line" }
    check(!NowContext.turnNote(at("2026-12-16T08:05:00Z", "Europe/Rome")).contains("24h")) { "the turn note carries no format guidance" }
    check(!NowContext.turnNote(at("2026-12-16T08:05:00Z", "Europe/Rome")).contains("user's language")) { "the turn note carries no format guidance" }
    println("Turn note checks passed: local time, offset and UTC time at winter and summer offsets, half-hour zones, UTC and midnight; format guidance once in the system line")
}
