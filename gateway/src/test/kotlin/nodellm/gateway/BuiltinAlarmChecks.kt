package nodellm.gateway

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import java.time.DayOfWeek

private fun arguments(vararg pairs: Pair<String, Any>): JsonObject = JsonObject().apply {
    pairs.forEach { (key, value) ->
        when (value) {
            is Number -> addProperty(key, value)
            is JsonElement -> add(key, value)
            else -> addProperty(key, value.toString())
        }
    }
}

private const val SENT = "Sent to the Clock app: "
private const val CONFIRM = "The Clock app may ask the person to confirm. NodeLLM cannot check that it was saved."

/** Host check: alarm_set, timer_set and alarm_dismiss through the built-in connection with a fake Clock app, and no phone. */
fun main() {
    val services = FakeServices()
    val tools = services.tools { 1_700_000_000_000L }
    val names = listOf("alarm_set", "timer_set", "alarm_dismiss")
    for (name in names) {
        val tool = tools.find(name)!!
        check(tool.service == BuiltinService.ALARMS) { "$name belongs to the alarms switch" }
        check(tool.description.length <= 200 && tool.description.contains("Use ") && tool.description.contains("Not ") && tool.description.contains("approves each call")) { "$name says use, not-for and approval" }
        check(tool.schema.get("type").asString == "object") { "$name has an object schema" }
    }
    check(BuiltinService.ALARMS.wireName == "alarms" && BuiltinService.entries[BuiltinService.entries.indexOf(BuiltinService.ALARMS)] == BuiltinService.ALARMS && BuiltinService.entries.last() == BuiltinService.SMS) { "alarms is before sms, so earlier permission codes stay" }

    // Off: not listed, nothing reaches the Clock app.
    val off = BuiltinConnection(tools)
    check(names.none { name -> off.tools().any { it.name == name } }) { "off alarm tools are not listed" }
    check(off.call("alarm_set", arguments("hour" to 7, "minute" to 30)) == (BuiltinService.ALARMS.offText to true)) { "off text answers" }
    check(services.alarms.alarms.isEmpty()) { "an off service sets nothing" }

    // On: each request reaches the source with the parsed values, and the answer says "sent".
    val on = BuiltinConnection(tools, setOf(BuiltinService.ALARMS))
    check(names.all { name -> on.tools().any { it.name == name } }) { "on alarm tools are listed" }
    val set = on.call("alarm_set", arguments("hour" to 7, "minute" to 30, "label" to " Gym ", "days" to "Mon, fri"))
    check(set.second == false && set.first == "${SENT}alarm at 07:30, repeating on mon, fri, label \"Gym\". $CONFIRM") { "alarm summary: ${set.first}" }
    check(services.alarms.alarms.last() == AlarmRequest(7, 30, "Gym", setOf(DayOfWeek.MONDAY, DayOfWeek.FRIDAY))) { "alarm fields reach the source" }
    val once = on.call("alarm_set", arguments("hour" to 0, "minute" to 0, "days" to ""))
    check(once.first == "${SENT}alarm at 00:00. $CONFIRM" && services.alarms.alarms.last() == AlarmRequest(0, 0, null, emptySet())) { "an empty days text is a one-time alarm" }

    // Regression (alarm_set): a model sent "days": [0] for a one-time alarm. A name array is the same list, an empty array is no days, numbers are refused with the form.
    val named = on.call("alarm_set", arguments("hour" to 7, "minute" to 30, "days" to JsonArray().apply { add("mon"); add("fri") }))
    check(named.second == false && services.alarms.alarms.last().days == setOf(DayOfWeek.MONDAY, DayOfWeek.FRIDAY)) { "a day-name array: ${named.first}" }
    val none = on.call("alarm_set", arguments("hour" to 7, "minute" to 30, "days" to JsonArray()))
    check(none.second == false && services.alarms.alarms.last().days.isEmpty()) { "an empty days array is a one-time alarm: ${none.first}" }
    for (once in listOf(JsonArray().apply { add(0) }, JsonArray().apply { add("0") }, JsonArray().apply { add("none") })) {
        val answer = on.call("alarm_set", arguments("hour" to 7, "minute" to 30, "days" to once))
        check(answer.second == false && services.alarms.alarms.last().days.isEmpty()) { "a no-repeat marker is a one-time alarm: $once -> ${answer.first}" }
    }
    val textual = on.call("alarm_set", arguments("hour" to 7, "minute" to 30, "days" to "0"))
    check(textual.second == false && services.alarms.alarms.last().days.isEmpty()) { "days \"0\" is a one-time alarm: ${textual.first}" }
    val numbers = on.call("alarm_set", arguments("hour" to 7, "minute" to 30, "days" to JsonArray().apply { add(3) }))
    check(numbers == ("days must be text such as mon,tue,fri; leave days out for a one-time alarm" to true)) { "an array of numbers is refused with the form: $numbers" }

    // alarm_set refusals never reach the Clock app.
    val before = services.alarms.alarms.size
    val refusals = mapOf(
        arguments("minute" to 30) to "hour is required",
        arguments("hour" to 7) to "minute is required",
        arguments("hour" to 24, "minute" to 0) to "hour must be from 0 to 23",
        arguments("hour" to 7, "minute" to 60) to "minute must be from 0 to 59",
        arguments("hour" to "7", "minute" to 0) to "hour must be a whole number",
        arguments("hour" to 7, "minute" to 0, "days" to "monday") to "days must be mon, tue, wed, thu, fri, sat or sun, separated by commas; leave days out for a one-time alarm",
        arguments("hour" to 7, "minute" to 0, "label" to "l".repeat(101)) to "label is longer than 100 characters",
    )
    for ((args, message) in refusals) {
        val answer = on.call("alarm_set", args)
        check(answer == (message to true)) { "alarm_set refused with '$message', got '${answer.first}'" }
    }
    check(services.alarms.alarms.size == before) { "refused alarms never reach the Clock app" }

    // timer_set: 1 to 86400 seconds, label optional.
    val timer = on.call("timer_set", arguments("seconds" to 300, "label" to "Pasta"))
    check(timer.first == "${SENT}timer of 300 seconds, label \"Pasta\". $CONFIRM" && services.alarms.timers.last() == (300 to "Pasta")) { "timer summary: ${timer.first}" }
    check(on.call("timer_set", arguments("seconds" to 86_400)).first == "${SENT}timer of 86400 seconds. $CONFIRM") { "a day is the longest timer" }
    for (bad in listOf(0, 86_401, -5)) check(on.call("timer_set", arguments("seconds" to bad)).second) { "timer $bad seconds is refused" }
    check(on.call("timer_set", JsonObject()).first == "seconds is required") { "a timer needs seconds" }
    check(on.call("timer_set", arguments("seconds" to "300")).first == "seconds must be a whole number") { "text seconds are refused" }

    // alarm_dismiss: next alarm by default, by time, or by label; never both.
    check(on.call("alarm_dismiss", JsonObject()).first == "${SENT}dismiss the next alarm. $CONFIRM Other apps cannot delete alarms silently, so the result is not confirmed.") { "dismiss with no target" }
    check(services.alarms.dismissals.last() == DismissTarget.NextAlarm) { "no target means the next alarm" }
    on.call("alarm_dismiss", arguments("hour" to 7))
    check(services.alarms.dismissals.last() == DismissTarget.AtTime(7, 0)) { "a time defaults the minute to 0" }
    on.call("alarm_dismiss", arguments("hour" to 7, "minute" to 45))
    check(services.alarms.dismissals.last() == DismissTarget.AtTime(7, 45)) { "a time with minutes" }
    on.call("alarm_dismiss", arguments("label" to "Gym"))
    check(services.alarms.dismissals.last() == DismissTarget.Labeled("Gym")) { "a label" }
    check(on.call("alarm_dismiss", arguments("hour" to 0, "minute" to 0, "label" to "Gym")).second.not()) { "a label wins over a defaulted time" }
    check(AlarmBridge.dismissTarget(arguments("hour" to 7, "label" to "Gym")) == DismissTarget.Labeled("Gym")) { "hour and label together dismiss by label" }
    check(on.call("alarm_dismiss", arguments("minute" to 5)) == ("minute needs hour" to true)) { "minute alone is refused" }
    check(on.call("alarm_dismiss", arguments("hour" to 25)).second) { "an hour out of range is refused" }

    // The Clock app is not in front, or the platform cannot start it: the model is told, nothing is claimed.
    services.alarms.unavailable = true
    check(on.call("alarm_set", arguments("hour" to 7, "minute" to 0)) == ("Open NodeLLM on the phone to set alarms." to true)) { "a hidden app is reported" }
    services.alarms.unavailable = false
    services.alarms.denied = true
    check(on.call("timer_set", arguments("seconds" to 60)) == ("Android permission not granted." to true)) { "a missing permission is reported" }
    services.alarms.denied = false

    // Result texts never claim the alarm is set or dismissed.
    for (answer in listOf(set.first, timer.first)) check(!answer.contains("has been set") && !answer.contains("set.") && answer.startsWith(SENT)) { "no claim of success: $answer" }
    println("Alarm checks passed: separate ALARMS switch (last service), approval-only calls, time, day and timer bounds, dismiss targets, refusals never sent, and 'sent to the Clock app' wording")
}
