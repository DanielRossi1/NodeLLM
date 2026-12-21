package nodellm.gateway

import com.google.gson.JsonObject

private class FixedDevice(private val status: DeviceStatus) : DeviceStatusSource {
    var reads = 0
    override fun read(): DeviceStatus { reads++; return status }
}

private fun argumentsOf(vararg pairs: Pair<String, String>) = JsonObject().apply { pairs.forEach { (key, value) -> addProperty(key, value) } }

/** Host check: utc_time, word_count and device_status with injected clock and device source, plus the tool definitions. */
fun main() {
    val tools = BuiltinTools.standard(clock = { 1_700_000_000_123L }, device = FixedDevice(DeviceStatus(83, true, 12_000_000_000L, 110_000_000_000L)))
    check(tools.all().map { it.name } == listOf("calc", "utc_time", "word_count", "device_status", "calendar_events", "contacts_search", "location_last_known", "network_status",
        "microphone_transcribe", "microphone_level", "sensors_read", "camera_capture", "calendar_add_event", "alarm_set", "timer_set", "alarm_dismiss", "sms_draft")) {
        "the four base tools, eight read bridges, calendar writing and three alarm tools"
    }
    for (tool in tools.all()) {
        check(tool.description.length <= 200 && tool.description.contains("Use ") && tool.description.contains("Not ")) { "${tool.name} says when to use it and when not" }
        check(tool.schema.get("type").asString == "object") { "${tool.name} has an object schema" }
    }

    // utc_time: the injected clock, as ISO-8601 UTC and epoch seconds.
    check(tools.find("utc_time")!!.handler(JsonObject()) == "utc: 2023-11-14T22:13:20.123Z\nepoch seconds: 1700000000") { "utc_time with a fixed clock" }

    // word_count: words, lines, characters and characters without spaces.
    val count = tools.find("word_count")!!
    check(count.handler(argumentsOf("text" to "")) == "words: 0\nlines: 0\ncharacters: 0\ncharacters without spaces: 0") { "an empty text" }
    check(count.handler(argumentsOf("text" to "one two\n three  ")) == "words: 3\nlines: 2\ncharacters: 16\ncharacters without spaces: 11") { "words, lines and spaces" }
    check(count.handler(argumentsOf("text" to "é😀 x")) == "words: 2\nlines: 1\ncharacters: 4\ncharacters without spaces: 3") { "characters are code points" }
    check(count.handler(argumentsOf("text" to "a".repeat(100_000))).startsWith("words: 1\nlines: 1\ncharacters: 100000")) { "the 100000-character limit is inclusive" }
    check(runCatching { count.handler(argumentsOf("text" to "a".repeat(100_001))) }.exceptionOrNull()?.message.orEmpty().contains("longer than 100000")) { "longer text is refused" }
    check(runCatching { count.handler(JsonObject()) }.exceptionOrNull()?.message == "text must be text") { "a missing text argument is refused" }

    // device_status: the fake source supplies the values; unknown fields are said to be unknown.
    val device = tools.find("device_status")!!
    check(device.handler(JsonObject()) == "battery: 83%, charging\nfree app storage: 12.00 GB free of 110.00 GB") { "known battery and storage" }
    check(BuiltinToolSet.deviceText(DeviceStatus(40, false, null, null)) == "battery: 40%, not charging\nfree app storage: unknown") { "unknown storage" }
    check(BuiltinToolSet.deviceText(DeviceStatus(null, null, null, null)) == "battery: unknown on this device\nfree app storage: unknown") { "no device readings" }
    check(BuiltinToolSet.deviceText(DeviceStatus(70, null, 1L, 2L)).startsWith("battery: 70%, charging state unknown")) { "unknown charging state" }
    val source = FixedDevice(DeviceStatus(1, false, 1L, 2L))
    BuiltinTools.standard(device = source).find("device_status")!!.handler(JsonObject())
    check(source.reads == 1) { "device_status reads the injected source once per call" }

    // Definitions: names, schema and the registry's own checks.
    check(runCatching { BuiltinTool("Bad-Name", "x", """{"type":"object"}""") { "" } }.isFailure) { "tool names are lowercase" }
    check(runCatching { BuiltinTool("ok_name", "x".repeat(201), """{"type":"object"}""") { "" } }.isFailure) { "descriptions are at most 200 characters" }
    check(runCatching { BuiltinTools(listOf(tools.find("calc")!!, tools.find("calc")!!)) }.isFailure) { "tool names are unique" }
    val connection = BuiltinConnection(tools)
    check(connection.call("nope", JsonObject()) == ("Unknown built-in tool: nope" to true)) { "an unknown tool is a failed call" }
    check(connection.call("calc", argumentsOf("expression" to "2+")) == ("The expression ends unexpectedly" to true)) { "bad calc input is a failed call" }
    check(connection.call("calc", argumentsOf("expression" to "17*23")) == ("391" to false)) { "a good call returns the text" }
    check(connection.tools().map { it.name } == tools.all().filter { it.service == null }.map { it.name }) { "the connection lists the base tools while every service is off" }
    println("Built-in tool checks passed: utc_time with a fixed clock, word_count limits and code points, device_status with a fake source (unknown fields explicit), definitions and failed calls")
}
