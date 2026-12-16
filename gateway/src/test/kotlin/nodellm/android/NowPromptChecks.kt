package nodellm.android

import java.time.ZoneId
import java.time.ZonedDateTime
import nodellm.core.*
import nodellm.gateway.NativePrompt

/** Date and time placement: date in the system prompt, time after the latest user turn; both stable for cache reuse. */
private const val LONG_TURN = "Seconda domanda, più lunga di quanto basti per una risposta breve"

fun main() {
    val zone = ZoneId.of("Europe/Rome")
    val morning = ZonedDateTime.of(2026, 11, 22, 9, 5, 0, 0, zone)
    val later = ZonedDateTime.of(2026, 11, 22, 17, 40, 0, 0, zone)
    val nextDay = ZonedDateTime.of(2026, 11, 23, 9, 5, 0, 0, zone)
    val messages = listOf(ChatMessage("user", "Prima domanda"), ChatMessage("assistant", "Prima risposta"), ChatMessage("user", "Che ore sono?"))
    val base = GenerationParameters()
    val first = NativePrompt("SYSTEM", base, now = morning).encode(messages)
    val system = first.second.first().toString(Charsets.UTF_8)
    check(system.contains("Current date: 2026-11-22 (Sunday), time zone Europe/Rome")) { "weekday and zone belong to the system prompt" }
    check(!system.contains("node's local time")) { "the clock must not enter the system prompt (the format example's 09:05 is not a clock)" }
    val latest = first.second.last().toString(Charsets.UTF_8)
    check(latest.startsWith("Che ore sono?") && latest.endsWith("The node's local time is 09:05 (Europe/Rome, UTC+01:00; UTC 08:05). ${TurnTail.LANGUAGE}")) { "time note follows the latest user turn" }
    check(first.second[1].toString(Charsets.UTF_8) == "Prima domanda") { "earlier user turns keep their bytes" }
    val later2 = NativePrompt("SYSTEM", base, now = later).encode(messages).second
    check(later2.first().toString(Charsets.UTF_8) == system) { "same day: system prompt bytes are identical, so the prefix is cached" }
    check(later2.last().toString(Charsets.UTF_8).endsWith("The node's local time is 17:40 (Europe/Rome, UTC+01:00; UTC 16:40). ${TurnTail.LANGUAGE}"))
    check(NativePrompt("SYSTEM", base, now = nextDay).encode(messages).second.first().toString(Charsets.UTF_8) != system) { "the date changes once a day" }
    val history = first.second.drop(1).dropLast(1).map { it.toList() }
    check(NativePrompt("SYSTEM", base, now = later).encode(messages).second.drop(1).dropLast(1).map { it.toList() } == history)
    check(NowContext.turnNote(morning) == "The node's local time is 09:05 (Europe/Rome, UTC+01:00; UTC 08:05). ${TurnTail.LANGUAGE}")
    check(first.second.first().toString(Charsets.UTF_8).contains(ActionGuidance.TEXT)) { "language and no-claim rules are always present" }
    check(!ActionGuidance.TEXT.contains("user's language") && ActionGuidance.TEXT.contains("a tool call in this turn returned success")) { "the language rule lives in the turn tail only" }
    val clientNote = NativePrompt("SYSTEM", base.copy(clientInstructions = "Be brief"), now = morning).encode(messages).second.last().toString(Charsets.UTF_8)
    check(clientNote.startsWith("Client instructions") && clientNote.endsWith("The node's local time is 09:05 (Europe/Rome, UTC+01:00; UTC 08:05). ${TurnTail.LANGUAGE}"))
    // Exact weekday line: English weekday, ISO date and IANA zone, so the model never has to translate a date.
    check(NowContext.systemLine(morning) == "Current date: 2026-11-22 (Sunday), time zone Europe/Rome. The date is the node's local date. ${NowContext.FORMAT_GUIDANCE}")
    // Format guidance lives in the system message only: once there, never in a turn tail (the tail is per turn and would break the cached prefix).
    check(system.split(NowContext.FORMAT_GUIDANCE).size == 2) { "the format guidance appears once in the system message" }
    check(!latest.contains(NowContext.FORMAT_GUIDANCE) && !latest.contains("24h")) { "the latest turn carries no format guidance" }
    // A new chat has other messages but the same system bytes; the prefix stays identical for the owner's KV cache.
    val fresh = NativePrompt("SYSTEM", base, now = later).encode(listOf(ChatMessage("user", "Ciao"))).second
    check(fresh.first().toString(Charsets.UTF_8) == system) { "a new chat reuses the system prefix bytes" }
    // Per-turn tail: only the latest user turn carries it. Earlier turns render bare, so a new message never changes their bytes.
    val earlier = NativePrompt("SYSTEM", base, now = later).encode(messages + ChatMessage("assistant", "Ok") + ChatMessage("user", LONG_TURN)).second
    check(earlier[1].toString(Charsets.UTF_8) == "Prima domanda" && earlier[3].toString(Charsets.UTF_8) == "Che ore sono?") { "earlier turns carry no tail" }
    check(earlier.last().toString(Charsets.UTF_8).startsWith("$LONG_TURN\n\n") && earlier.last().toString(Charsets.UTF_8).endsWith("The node's local time is 17:40 (Europe/Rome, UTC+01:00; UTC 16:40). ${TurnTail.LANGUAGE}")) { "the latest turn carries the tail" }
    check(earlier.copyOfRange(1, 3).map { it.toList() } == first.second.copyOfRange(1, 3).map { it.toList() }) { "history bytes are unchanged by a new turn" }
    check(NativePrompt("SYSTEM", base, now = nextDay).encode(messages).second.last().toString(Charsets.UTF_8).endsWith("The node's local time is 09:05 (Europe/Rome, UTC+01:00; UTC 08:05). ${TurnTail.LANGUAGE}"))
    // Another chat with the same system settings shares the system prefix, even with a different first message.
    val otherChat = NativePrompt("SYSTEM", base, now = later).encode(listOf(ChatMessage("user", "Altra chat"))).second
    check(otherChat.first().toString(Charsets.UTF_8) == system) { "two chats share the system prefix" }
    println("Now prompt checks passed: date in system prompt, time after latest user turn, cache-stable prefixes, tail on the latest turn only, language and no-claim guidance")
}
