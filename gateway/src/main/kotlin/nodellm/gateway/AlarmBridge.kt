package nodellm.gateway

import com.google.gson.JsonObject
import java.time.DayOfWeek

/** An alarm at a 24-hour wall-clock time, repeating on [days] (empty means once). */
data class AlarmRequest(val hour: Int, val minute: Int, val label: String?, val days: Set<DayOfWeek>)

/** Which alarm a dismiss request names: the next one, one at a time, or one with a label. */
sealed interface DismissTarget {
    data object NextAlarm : DismissTarget
    data class AtTime(val hour: Int, val minute: Int) : DismissTarget
    data class Labeled(val label: String) : DismissTarget
}

/**
 * The phone's Clock app, reached by intent. Each call hands the request to the Clock app and returns; the Clock app may ask
 * the person to confirm, and Android does not tell NodeLLM whether it was saved. Throws [ServiceUnavailable] when the app is
 * not in front or no clock app answers the request.
 */
interface AlarmSource {
    fun setAlarm(request: AlarmRequest)
    fun setTimer(seconds: Int, label: String?)
    fun dismiss(target: DismissTarget)

    companion object {
        /** Placeholder until a platform implements the source; every call answers that the device cannot provide it. */
        val UNIMPLEMENTED: AlarmSource = object : AlarmSource {
            override fun setAlarm(request: AlarmRequest) = throw ServiceUnavailable(NOT_IMPLEMENTED_ON_PLATFORM)
            override fun setTimer(seconds: Int, label: String?) = throw ServiceUnavailable(NOT_IMPLEMENTED_ON_PLATFORM)
            override fun dismiss(target: DismissTarget) = throw ServiceUnavailable(NOT_IMPLEMENTED_ON_PLATFORM)
        }
    }
}

/**
 * The alarm_set, timer_set and alarm_dismiss tools. All three change the Clock app's state, so mcp.call asks the master for
 * each call. Labels are at most 100 characters; a timer lasts 1 second to 24 hours.
 */
internal object AlarmBridge {
    const val MAX_LABEL = 100
    const val MAX_TIMER_SECONDS = 86_400
    /** What a model writes in days for a one-time alarm; a number meaning a weekday is not guessed. */
    private val NO_REPEAT = setOf("0", "none", "once", "never", "no")
    private const val DAYS_FORM = "days must be text such as mon,tue,fri; leave days out for a one-time alarm"
    private const val LATER_CONFIRM = "The Clock app may ask the person to confirm. NodeLLM cannot check that it was saved."
    private val DAY_NAMES = mapOf("mon" to DayOfWeek.MONDAY, "tue" to DayOfWeek.TUESDAY, "wed" to DayOfWeek.WEDNESDAY, "thu" to DayOfWeek.THURSDAY,
        "fri" to DayOfWeek.FRIDAY, "sat" to DayOfWeek.SATURDAY, "sun" to DayOfWeek.SUNDAY)

    fun tools(source: AlarmSource): List<BuiltinTool> = listOf(alarmSet(source), timerSet(source), alarmDismiss(source))

    private fun alarmSet(source: AlarmSource) = BuiltinTool("alarm_set",
        "Asks the phone's Clock app to set an alarm at a 24-hour time, optionally on days. The master approves each call. Use to set a wake-up alarm. Not for timers.",
        """{"type":"object","properties":{"hour":{"type":"integer","minimum":0,"maximum":23,"description":"Hour, 0 to 23"},""" +
            """"minute":{"type":"integer","minimum":0,"maximum":59,"description":"Minute, 0 to 59"},""" +
            """"label":{"type":"string","description":"Alarm name, up to 100 characters"},""" +
            """"days":{"type":"string","description":"Comma-separated day names such as mon,tue,fri; omit it for a one-time alarm"}},"required":["hour","minute"]}""",
        BuiltinService.ALARMS) { arguments ->
        val request = AlarmRequest(BuiltinToolSet.requiredInteger(arguments, "hour", 0..23), BuiltinToolSet.requiredInteger(arguments, "minute", 0..59),
            BuiltinToolSet.optionalString(arguments, "label", MAX_LABEL), days(arguments))
        source.setAlarm(request)
        "Sent to the Clock app: alarm at ${"%02d:%02d".format(request.hour, request.minute)}${repeat(request.days)}${request.label?.let { ", label \"$it\"" }.orEmpty()}. $LATER_CONFIRM"
    }

    private fun timerSet(source: AlarmSource) = BuiltinTool("timer_set",
        "Asks the phone's Clock app to start a countdown timer of 1 to 86400 seconds. The master approves each call. Use for a countdown. Not for alarms at a clock time.",
        """{"type":"object","properties":{"seconds":{"type":"integer","minimum":1,"maximum":$MAX_TIMER_SECONDS,"description":"Length in seconds, 1 to 86400"},""" +
            """"label":{"type":"string","description":"Timer name, up to 100 characters"}},"required":["seconds"]}""",
        BuiltinService.ALARMS) { arguments ->
        val seconds = BuiltinToolSet.requiredInteger(arguments, "seconds", 1..MAX_TIMER_SECONDS)
        val label = BuiltinToolSet.optionalString(arguments, "label", MAX_LABEL)
        source.setTimer(seconds, label)
        "Sent to the Clock app: timer of $seconds seconds${label?.let { ", label \"$it\"" }.orEmpty()}. $LATER_CONFIRM"
    }

    private fun alarmDismiss(source: AlarmSource) = BuiltinTool("alarm_dismiss",
        "Asks the phone's Clock app to dismiss an alarm by time or label; with neither, the next alarm. The master approves each call. Use to cancel, delete, turn off or dismiss an alarm. Not for timers.",
        """{"type":"object","properties":{"hour":{"type":"integer","minimum":0,"maximum":23,"description":"Alarm hour, 0 to 23"},""" +
            """"minute":{"type":"integer","minimum":0,"maximum":59,"description":"Alarm minute; default 0"},""" +
            """"label":{"type":"string","description":"Alarm name, up to 100 characters"}}}""",
        BuiltinService.ALARMS) { arguments ->
        val target = dismissTarget(arguments)
        source.dismiss(target)
        "Sent to the Clock app: dismiss ${describe(target)}. $LATER_CONFIRM Other apps cannot delete alarms silently, so the result is not confirmed."
    }

    internal fun days(arguments: JsonObject): Set<DayOfWeek> {
        val text = daysText(arguments) ?: return emptySet()
        if (text.split(',').all { it.trim().lowercase() in NO_REPEAT }) return emptySet()
        return text.split(',').map { part ->
            val name = part.trim().lowercase()
            DAY_NAMES[name] ?: throw IllegalArgumentException("days must be mon, tue, wed, thu, fri, sat or sun, separated by commas; leave days out for a one-time alarm")
        }.toSet()
    }

    /**
     * The days as comma-separated text. A JSON array of day names is accepted as the same list, and an empty array means no days;
     * anything else that is not text (a number, an array of numbers) is refused with the accepted form, so the model can retry.
     */
    private fun daysText(arguments: JsonObject): String? {
        val value = arguments.get("days")
        if (value == null || !value.isJsonArray) return BuiltinToolSet.optionalString(arguments, "days", MAX_DAYS_CHARACTERS)
        val names = value.asJsonArray.map { item ->
            require(item.isJsonPrimitive && (item.asJsonPrimitive.isString || item.asString in NO_REPEAT)) { DAYS_FORM }
            item.asString.trim()
        }.filter { it.isNotEmpty() }
        return names.joinToString(",").takeIf { it.isNotEmpty() }?.also { require(it.length <= MAX_DAYS_CHARACTERS) { "days is longer than $MAX_DAYS_CHARACTERS characters" } }
    }

    internal fun dismissTarget(arguments: JsonObject): DismissTarget {
        val hasHour = arguments.has("hour")
        val label = BuiltinToolSet.optionalString(arguments, "label", MAX_LABEL)
        // A label names the alarm exactly; a small model often adds hour 0 and minute 0 as "defaults", so with a label the time is ignored.
        if (label != null) return DismissTarget.Labeled(label)
        require(hasHour || !arguments.has("minute")) { "minute needs hour" }
        if (hasHour) return DismissTarget.AtTime(BuiltinToolSet.requiredInteger(arguments, "hour", 0..23),
            if (arguments.has("minute")) BuiltinToolSet.integer(arguments, "minute", 0, 0..59) else 0)
        return DismissTarget.NextAlarm
    }

    private fun describe(target: DismissTarget): String = when (target) {
        DismissTarget.NextAlarm -> "the next alarm"
        is DismissTarget.AtTime -> "the alarm at ${"%02d:%02d".format(target.hour, target.minute)}"
        is DismissTarget.Labeled -> "the alarm labelled \"${target.label}\""
    }

    private fun repeat(days: Set<DayOfWeek>): String =
        if (days.isEmpty()) "" else ", repeating on " + days.sortedBy { it.value }.joinToString(", ") { it.name.lowercase().take(3) }

    private const val MAX_DAYS_CHARACTERS = 40
}
