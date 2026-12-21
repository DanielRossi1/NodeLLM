package nodellm.gateway

import com.google.gson.JsonObject
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/** The tools the built-in server ships with. Each takes its clock or device source from the caller, so tests run them without a phone. */
internal object BuiltinToolSet {
    const val WORD_COUNT_CHARACTERS = 100_000
    private val WHITESPACE = Regex("\\s+")
    private const val BYTES_PER_GB = 1_000_000_000.0

    fun all(clock: () -> Long, device: DeviceStatusSource, sources: ServiceSources, zone: ZoneId = ZoneId.systemDefault(),
            switches: ServiceSwitchView = ServiceSwitchView()): List<BuiltinTool> =
        listOf(calc(), utcTime(clock), wordCount(), deviceStatus(device),
            CalendarBridge.tool(sources.calendar, clock, zone), ContactsBridge.tool(sources.contacts),
            LocationBridge.tool(sources.location), NetworkBridge.tool(sources.network),
            MicrophoneBridge.transcribeTool(sources.transcription), MicrophoneBridge.levelTool(sources.microphone),
            SensorsBridge.tool(sources.sensors), CameraBridge.tool(sources.camera, clock)) +
            CalendarWriteBridge.tool(sources.calendarWrite, zone) + AlarmBridge.tools(sources.alarms) +
            SmsBridge.tool(sources.sms, sources.contacts, switches)

    fun calc() = BuiltinTool("calc",
        "Exact arithmetic: add, subtract, multiply, divide, remainder, power, sqrt, abs, min, max, round. Use for any calculation. Not for text, dates or unit conversion.",
        """{"type":"object","properties":{"expression":{"type":"string","description":"Math expression, for example (17*23)+4 or sqrt(2)"}},"required":["expression"]}""") { arguments ->
        Calculator.evaluate(string(arguments, "expression", Calculator.MAX_EXPRESSION))
    }

    fun utcTime(clock: () -> Long) = BuiltinTool("utc_time",
        "Current date and time in UTC, as ISO-8601 and epoch seconds. Use when asked the time or date. Not for local time zones or time differences.",
        """{"type":"object","properties":{}}""") {
        val now = Instant.ofEpochMilli(clock())
        "utc: $now\nepoch seconds: ${now.epochSecond}"
    }

    fun wordCount() = BuiltinTool("word_count",
        "Counts words, lines and characters in text the user gives you. Use for length or word counts. Not for summaries, translation or spelling.",
        """{"type":"object","properties":{"text":{"type":"string","description":"The text to count, up to 100000 characters"}},"required":["text"]}""") { arguments ->
        counts(string(arguments, "text", WORD_COUNT_CHARACTERS))
    }

    fun deviceStatus(device: DeviceStatusSource) = BuiltinTool("device_status",
        "Phone battery level, charging state and free app storage. Use when asked about battery or storage. Not for network, apps or personal data.",
        """{"type":"object","properties":{}}""") { _ -> deviceText(device.read()) }

    /** Words are runs of non-space text; lines are newline-separated, so an empty text has none. */
    internal fun counts(text: String): String {
        val words = text.trim().let { if (it.isEmpty()) 0 else it.split(WHITESPACE).size }
        val lines = if (text.isEmpty()) 0 else text.count { it == '\n' } + 1
        var withoutSpaces = 0
        var index = 0
        while (index < text.length) {
            val code = text.codePointAt(index)
            if (!Character.isWhitespace(code)) withoutSpaces++
            index += Character.charCount(code)
        }
        return "words: $words\nlines: $lines\ncharacters: ${text.codePointCount(0, text.length)}\ncharacters without spaces: $withoutSpaces"
    }

    internal fun deviceText(status: DeviceStatus): String {
        val battery = status.batteryPercent?.let { percent ->
            "$percent%, " + when (status.charging) { true -> "charging"; false -> "not charging"; null -> "charging state unknown" }
        } ?: "unknown on this device"
        val storage = if (status.freeStorageBytes == null || status.totalStorageBytes == null) "unknown"
            else String.format(Locale.ROOT, "%.2f GB free of %.2f GB", status.freeStorageBytes / BYTES_PER_GB, status.totalStorageBytes / BYTES_PER_GB)
        return "battery: $battery\nfree app storage: $storage"
    }

    /** An optional whole-number argument within [range]; [default] when absent. A model cannot pass text or a fraction. */
    internal fun integer(arguments: JsonObject, field: String, default: Int, range: IntRange): Int {
        val value = arguments.get(field) ?: return default
        require(value.isJsonPrimitive && value.asJsonPrimitive.isNumber) { "$field must be a whole number" }
        val number = value.asDouble
        require(number % 1.0 == 0.0) { "$field must be a whole number" }
        require(number >= range.first && number <= range.last) { "$field must be from ${range.first} to ${range.last}" }
        return number.toInt()
    }

    /** A required whole number within [range]: absent is refused, the rest as [integer]. */
    internal fun requiredInteger(arguments: JsonObject, field: String, range: IntRange): Int {
        require(arguments.has(field)) { "$field is required" }
        return integer(arguments, field, range.first, range)
    }

    /** An optional true or false; absent is [default]. Text such as "true" is refused. */
    internal fun boolean(arguments: JsonObject, field: String, default: Boolean): Boolean {
        val value = arguments.get(field) ?: return default
        require(value.isJsonPrimitive && value.asJsonPrimitive.isBoolean) { "$field must be true or false" }
        return value.asBoolean
    }

    /** An optional text argument, bounded; blank text counts as absent. */
    internal fun optionalString(arguments: JsonObject, field: String, maximum: Int): String? =
        arguments.get(field)?.let { string(arguments, field, maximum) }?.trim()?.takeIf { it.isNotEmpty() }

    /** A required text argument, bounded: a model cannot pass a value that is not text or exceeds the limit. */
    internal fun string(arguments: JsonObject, field: String, maximum: Int): String {
        val value = arguments.get(field)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
        require(value != null) { "$field must be text" }
        require(value.length <= maximum) { "$field is longer than $maximum characters" }
        return value
    }
}
