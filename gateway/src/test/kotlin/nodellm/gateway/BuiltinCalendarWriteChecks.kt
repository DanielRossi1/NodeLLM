package nodellm.gateway

import com.google.gson.JsonObject
import java.time.LocalDateTime
import java.time.ZoneOffset

private fun arguments(vararg pairs: Pair<String, Any>): JsonObject = JsonObject().apply {
    pairs.forEach { (key, value) ->
        when (value) {
            is Number -> addProperty(key, value)
            is Boolean -> addProperty(key, value)
            else -> addProperty(key, value.toString())
        }
    }
}

private fun utcMillis(text: String): Long = LocalDateTime.parse(text).toInstant(ZoneOffset.UTC).toEpochMilli()

/** Host check: calendar_add_event through the built-in connection with a fake calendar writer, UTC zone, and no phone. */
fun main() {
    val services = FakeServices()
    val tools = services.tools { 1_700_000_000_000L }
    val tool = tools.find("calendar_add_event")!!
    check(tool.service == BuiltinService.CALENDAR_WRITE && BuiltinService.CALENDAR_WRITE.wireName == "calendar_write") { "the write tool has its own switch" }
    check(tool.description.length <= 200 && tool.description.contains("Use ") && tool.description.contains("Not ") && tool.description.contains("approves each call")) { "description says use, not-for and approval" }
    check(McpCallTool(McpServers(null, McpMemoryVault(), { 0L }, tools) { _, _, _ -> error("unused") }).readOnly == false) { "built-in tools run through mcp.call, which is never read-only, so each call needs approval" }

    // Off: not listed, nothing is written.
    val off = BuiltinConnection(tools)
    check(off.tools().none { it.name == "calendar_add_event" }) { "an off write tool is not listed" }
    check(off.call("calendar_add_event", arguments("title" to "x", "start" to "2026-12-20T09:00")) == (BuiltinService.CALENDAR_WRITE.offText to true)) { "off text answers" }
    check(services.calendarWrite.added.isEmpty()) { "an off service writes nothing" }

    // Write-only tools with UTC so the times are checkable on every host.
    val writer = FakeCalendarWrite()
    val utc = BuiltinConnection(BuiltinTools(listOf(CalendarWriteBridge.tool(writer, ZoneOffset.UTC))), setOf(BuiltinService.CALENDAR_WRITE))
    check(utc.tools().any { it.name == "calendar_add_event" }) { "an on write tool is listed" }

    val added = utc.call("calendar_add_event", arguments("title" to "Dentist", "start" to "2026-12-20T09:00", "duration_minutes" to 45, "location" to " Clinic ", "description" to "bring card"))
    check(added.second == false) { "a valid event is added: ${added.first}" }
    check(added.first == "Added the event \"Dentist\" from 2026-12-20 09:00 +00:00 to 2026-12-20 09:45 +00:00 in \"Work\". The calendar provider stored it.") { "summary: ${added.first}" }
    val event = writer.added.last()
    check(event.startMillis == utcMillis("2026-12-20T09:00") && event.endMillis == utcMillis("2026-12-20T09:45") && !event.allDay) { "local time uses the phone zone" }
    check(event.location == "Clinic" && event.description == "bring card") { "location is trimmed, description kept" }

    // Offsets are honoured; without an end the default is 60 minutes.
    CalendarWriteBridge.event(arguments("title" to "Call", "start" to "2026-12-20T09:00+01:00"), ZoneOffset.UTC).let {
        check(it.startMillis == utcMillis("2026-12-20T08:00") && it.endMillis - it.startMillis == 3_600_000L) { "an offset is honoured and the default is 60 minutes" }
    }
    CalendarWriteBridge.event(arguments("title" to "Call", "start" to "2026-12-20T09:00", "end" to "2026-12-20T10:30"), ZoneOffset.UTC).let {
        check(it.endMillis == utcMillis("2026-12-20T10:30")) { "an explicit end is used" }
    }

    // Regression (calendar_add_event): a model gave both end and duration_minutes. They are accepted when they agree.
    CalendarWriteBridge.event(arguments("title" to "A", "start" to "2026-12-20T10:00:00", "end" to "2026-12-20T10:30:00", "duration_minutes" to 30), ZoneOffset.UTC).let {
        check(it.endMillis - it.startMillis == 1_800_000L) { "an agreeing end and duration are accepted" }
    }

    // Refusals: none reaches the writer.
    val before = writer.added.size
    val refusals = mapOf(
        arguments("title" to "A", "start" to "2026-12-20T09:00", "end" to "2026-12-20T08:00") to "end must be after start",
        arguments("title" to "A", "start" to "2026-12-20T09:00", "end" to "2026-12-20T10:00", "duration_minutes" to 30) to "end and duration_minutes disagree; give only one of them",
        arguments("title" to "A", "start" to "2026-12-20T09:00", "duration_minutes" to 0) to "duration_minutes must be from 1 to 43200",
        arguments("title" to "A", "start" to "2026-12-20T09:00", "duration_minutes" to 43_201) to "duration_minutes must be from 1 to 43200",
        arguments("title" to "A", "start" to "2026-12-20T09:00", "end" to "2026-01-20T09:00") to "end must be after start",
        arguments("title" to "A", "start" to "2026-12-20T09:00", "end" to "2027-01-25T09:00") to "an event lasts at most 30 days",
        arguments("title" to " ", "start" to "2026-12-20T09:00") to "title must not be blank",
        arguments("title" to "a".repeat(201), "start" to "2026-12-20T09:00") to "title is longer than 200 characters",
        arguments("start" to "2026-12-20T09:00") to "title must be text",
        arguments("title" to "A", "start" to "tomorrow at nine") to "start must be a date and time, such as 2026-12-20T09:00 or 2026-12-20T09:00+01:00",
        arguments("title" to "A", "start" to "2026-12-20T09:00", "location" to "l".repeat(201)) to "location is longer than 200 characters",
        arguments("title" to "A", "start" to "2026-12-20T09:00", "description" to "d".repeat(1_001)) to "description is longer than 1000 characters",
        arguments("title" to "A", "start" to "2026-12-20T09:00", "all_day" to "yes") to "all_day must be true or false",
        arguments("title" to "A", "start" to "2026-12-20", "all_day" to true, "duration_minutes" to 30) to "duration_minutes is not used for all-day events; give end as a date",
        arguments("title" to "A", "start" to "2026-12-20T09:00", "all_day" to true) to "start must be a date, such as 2026-12-20, for an all-day event",
        arguments("title" to "A", "start" to "2026-12-20", "end" to "2026-12-19", "all_day" to true) to "end must not be before start",
        arguments("title" to "A", "start" to "2026-12-01", "end" to "2026-12-31", "all_day" to true) to "an all-day event lasts at most 30 days",
    )
    for ((args, message) in refusals) {
        val answer = utc.call("calendar_add_event", args)
        check(answer == (message to true)) { "refused with '$message', got '${answer.first}'" }
    }
    check(writer.added.size == before) { "refused arguments never reach the calendar" }

    // The longest allowed span: 30 days; an all-day event from one day to the 30th day inclusive.
    check(utc.call("calendar_add_event", arguments("title" to "Trip", "start" to "2026-12-01T09:00", "duration_minutes" to 43_200)).second == false) { "30 days is allowed" }
    check(utc.call("calendar_add_event", arguments("title" to "Trip", "start" to "2026-12-01", "end" to "2026-12-30", "all_day" to true)).second == false) { "30 all-day days are allowed" }

    // All-day: UTC midnight, end exclusive; a single day names one date in the summary.
    val allDay = CalendarWriteBridge.event(arguments("title" to "Holiday", "start" to "2026-12-20", "all_day" to true), ZoneOffset.UTC)
    check(allDay.allDay && allDay.startMillis == utcMillis("2026-12-20T00:00") && allDay.endMillis == utcMillis("2026-12-21T00:00")) { "a single all-day event spans its day" }
    val span = CalendarWriteBridge.event(arguments("title" to "Course", "start" to "2026-12-20", "end" to "2026-12-22", "all_day" to true), ZoneOffset.UTC)
    check(span.endMillis == utcMillis("2026-12-23T00:00")) { "the end date is the last day, inclusive" }
    check(CalendarWriteBridge.text(CreatedCalendarEvent("Holiday", allDay.startMillis, allDay.endMillis, true, null), ZoneOffset.UTC) == "Added the event \"Holiday\" all day on 2026-12-20. The calendar provider stored it.") { "one-day all-day summary" }

    // Blank optional text is absent; a missing permission and an unavailable calendar answer, not crash.
    check(CalendarWriteBridge.event(arguments("title" to "A", "start" to "2026-12-20T09:00", "location" to "  "), ZoneOffset.UTC).location == null) { "a blank location is absent" }
    services.calendarWrite.denied = true
    check(BuiltinConnection(services.tools { 0L }, setOf(BuiltinService.CALENDAR_WRITE)).call("calendar_add_event", arguments("title" to "A", "start" to "2026-12-20T09:00")) == ("Android permission not granted." to true)) { "a missing permission answers" }
    services.calendarWrite.denied = false; services.calendarWrite.unavailable = true
    check(BuiltinConnection(services.tools { 0L }, setOf(BuiltinService.CALENDAR_WRITE)).call("calendar_add_event", arguments("title" to "A", "start" to "2026-12-20T09:00")).second) { "no writable calendar is reported" }

    // The read switch is separate: the read tool stays off when only the write switch is on.
    check(BuiltinConnection(services.tools { 0L }, setOf(BuiltinService.CALENDAR_WRITE)).tools().none { it.name == "calendar_events" }) { "writing does not switch reading on" }
    println("Calendar write checks passed: separate switch, approval-only call, ISO and all-day times, bounds, refusals never written, summary, and permission or unavailable answers")
}
