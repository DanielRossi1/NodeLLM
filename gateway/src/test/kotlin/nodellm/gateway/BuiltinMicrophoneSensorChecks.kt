package nodellm.gateway

import com.google.gson.JsonObject
import java.io.File
import java.nio.file.Files
import nodellm.core.*

private fun failure(connection: McpConnection, tool: String, arguments: JsonObject = JsonObject()) = connection.call(tool, arguments)

private fun microphoneConnection(services: FakeServices, vararg on: BuiltinService) =
    BuiltinConnection(services.tools { 0L }, setOf(*on))

/** Host check: the microphone and sensor bridges through the built-in connection, with fake sources and no phone. */
fun main() {
    val services = FakeServices()
    val tools = services.tools { 0L }

    // Definitions: fixed names, the right service, short descriptions that say when to use and when not.
    check(tools.find("microphone_transcribe")?.service == BuiltinService.MICROPHONE) { "transcribe belongs to the microphone" }
    check(tools.find("microphone_level")?.service == BuiltinService.MICROPHONE) { "level belongs to the microphone" }
    check(tools.find("sensors_read")?.service == BuiltinService.SENSORS) { "sensors_read belongs to the sensors" }
    for (name in listOf("microphone_transcribe", "microphone_level")) {
        val description = tools.find(name)!!.description
        check(description.contains("only during this call") && description.contains("Use ") && description.contains("Not ")) { "$name says it records only during the call and when to use it" }
    }
    check(tools.find("microphone_level")!!.description.contains("dBFS") && tools.find("microphone_level")!!.description.contains("not dB SPL")) { "level says dBFS, not dB SPL" }
    check(tools.find("sensors_read")!!.description.let { it.contains("Use ") && it.contains("Not ") }) { "sensors_read says when to use it and when not" }
    check(BuiltinService.MICROPHONE.wireName == "microphone" && BuiltinService.SENSORS.wireName == "sensors") { "wire names are fixed" }
    check(BuiltinService.SENSORS.ordinal == 5 && BuiltinService.CAMERA.ordinal == 6 && BuiltinService.entries.last() == BuiltinService.SMS) { "the new services are appended, so Android request codes stay stable" }

    // Switch off: nothing is listed, nothing is read, the owner's text answers.
    val off = BuiltinConnection(tools)
    check(off.tools().map { it.name }.none { it.startsWith("microphone_") || it == "sensors_read" }) { "off services are not listed" }
    check(failure(off, "microphone_transcribe") == (BuiltinService.MICROPHONE.offText to true)) { "transcribe off text" }
    check(failure(off, "sensors_read") == (BuiltinService.SENSORS.offText to true)) { "sensors off text" }
    check(services.microphone.recordCalls.isEmpty() && services.sensors.reads == 0) { "an off service reads nothing" }

    // Switch on: the level and sensor reads go through the connection.
    val on = microphoneConnection(services, BuiltinService.MICROPHONE, BuiltinService.SENSORS)

    // Level: default 3 seconds, bounds 1..10, dBFS text that says it is not dB SPL. The fake audio is a constant 1000 of 32768.
    val level = failure(on, "microphone_level")
    check(level == ("Sound level over 3 seconds (dBFS: relative to full scale, not calibrated dB SPL):\naverage: -30.3 dBFS\npeak: -30.3 dBFS" to false)) { "level text" }
    check(services.microphone.recordCalls.last() == 3) { "the default is 3 seconds" }
    check(services.microphone.inputs.all { it == MicrophoneInput.RAW }) { "the level reads the raw signal, never the conversation input" }
    check(!failure(on, "microphone_level", argumentsWith("seconds" to 10)).second && services.microphone.recordCalls.last() == 10) { "10 seconds is allowed" }
    for (bad in listOf(0, 11)) check(failure(on, "microphone_level", argumentsWith("seconds" to bad)).second) { "seconds $bad is refused" }
    check(services.microphone.recordCalls.size == 2) { "refused seconds never reach the microphone" }
    services.microphone.audio = ShortArray(1600)
    check(failure(on, "microphone_level") == (MicrophoneBridge.MUTED to true)) { "digital silence is the muted message" }
    services.microphone.audio = ShortArray(1600) { 1000 }

    // Permission missing and microphone unavailable: failed results with the reason, nothing crashes.
    services.microphone.denied = true
    check(failure(on, "microphone_level") == ("Android permission not granted." to true)) { "level without permission" }
    services.microphone.denied = false
    services.microphone.unavailable = true
    check(failure(on, "microphone_level") == ("The microphone could not be opened." to true)) { "a microphone that cannot open is said plainly" }
    services.microphone.unavailable = false

    // Formatters: an empty transcript, an unknown language, and level values that cannot be real dBFS are refused.
    check(MicrophoneBridge.transcriptText(Transcript("  ", null, 4.0), 5) == "No speech was heard.") { "no speech is a clear text" }
    check(MicrophoneBridge.transcriptText(Transcript("x".repeat(5_000), "en", 1.0), 5).endsWith("[cut]")) { "long transcripts are cut and say so" }
    check(runCatching { MicrophoneBridge.levelText(SoundLevel(Double.NaN, -3.0, 2)) }.isFailure) { "NaN is refused" }
    check(runCatching { MicrophoneBridge.levelText(SoundLevel(3.0, -3.0, 2)) }.isFailure) { "a level above full scale is refused" }
    check(runCatching { MicrophoneBridge.levelText(SoundLevel(Double.NEGATIVE_INFINITY, -3.0, 2)) }.isFailure) { "silence must be a finite floor, not -infinity" }

    // Sensors: the formatting, meanings and inventory are checked in BuiltinSensorsChecks; here only the permission path.
    services.sensors.denied = true
    check(failure(on, "sensors_read") == ("Android permission not granted." to true)) { "sensors denied" }
    services.sensors.denied = false

    // Sources that are not written yet, and hosts without a phone: the device says so, nothing is invented.
    val placeholder = BuiltinTools.standard({ 0L }, sources = ServiceSources(services.calendar, services.contacts, services.location, services.network, services.permissions))
    val placeholderOn = BuiltinConnection(placeholder, setOf(BuiltinService.MICROPHONE, BuiltinService.SENSORS))
    check(failure(placeholderOn, "microphone_level") == ("Not implemented on this platform yet" to true)) { "the platform placeholder says so" }
    check(failure(placeholderOn, "sensors_read") == ("Not implemented on this platform yet" to true)) { "the sensor placeholder says so" }
    val hostNone = BuiltinConnection(BuiltinTools.standard({ 0L }), BuiltinService.entries.toSet())
    check(failure(hostNone, "microphone_transcribe") == ("Android permission not granted." to true)) { "the host default denies the microphone" }
    check(failure(hostNone, "sensors_read") == ("Android permission not granted." to true)) { "the host default denies the sensors" }

    // Switch gating: the microphone needs its permission before ON; sensors need none on Android.
    val directory = Files.createTempDirectory("builtin-mic-sensors").toFile()
    val permissions = FakePermissions()
    val gated = FakeServices(permissions = permissions)
    val servers = McpServers(directory, McpMemoryVault(), { 0L }, gated.tools { 0L }) { _, _, _ -> error("no external server in this check") }
    check(servers.setBuiltinService(BuiltinService.MICROPHONE, true) == SwitchChange.PERMISSION_NEEDED) { "the microphone asks for its permission first" }
    permissions.granted += BuiltinService.MICROPHONE
    check(servers.setBuiltinService(BuiltinService.MICROPHONE, true) == SwitchChange.CHANGED) { "the microphone switch turns ON when granted" }
    check(servers.setBuiltinService(BuiltinService.SENSORS, true) == SwitchChange.PERMISSION_NEEDED) { "sensors are gated by the same switch rule on hosts" }
    permissions.granted += BuiltinService.SENSORS
    check(servers.setBuiltinService(BuiltinService.SENSORS, true) == SwitchChange.CHANGED) { "sensors turn ON once the platform grants them" }
    check(McpFindTool(servers).execute(user, mapOf("query" to "microphone")) { false }.output.contains("tool microphone_transcribe")) { "an ON microphone is searchable" }
    check(servers.builtinServices().single { it.service == BuiltinService.SENSORS }.let { it.enabled && it.permissionGranted }) { "sensors show ON and granted" }
    check(servers.call("Built-in tools", "sensors_read", JsonObject()).second.not()) { "an ON sensor service answers through the registry" }
    println("Built-in microphone and sensor checks passed: definitions, off services read nothing, level bounds, permission and unavailable paths, dBFS text, muted silence, sensor permission, placeholder and host defaults, switch gating")
}

private val user = Identity("user-1", "client-1", Role.USER, Scopes.user)
