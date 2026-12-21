package nodellm.gateway

import com.google.gson.JsonObject

private val jpegHeader = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())

/** Host check: the camera bridge through the built-in connection with a fake camera and no phone. */
fun main() {
    val services = FakeServices()
    val tools = services.tools { 1_700_000_000_000L }
    val tool = tools.find("camera_capture")!!
    check(tool.service == BuiltinService.CAMERA && BuiltinService.CAMERA.wireName == "camera") { "the camera tool belongs to the camera switch" }
    check(tool.description.length <= 200 && tool.description.contains("only while NodeLLM is open") && tool.description.contains("approves each call")) { "description states foreground and approval" }

    val off = BuiltinConnection(tools)
    check(off.tools().none { it.name == "camera_capture" }) { "an off camera is not listed" }
    check(off.call("camera_capture", JsonObject()) == (BuiltinService.CAMERA.offText to true)) { "off text answers" }
    check(services.camera.facings.isEmpty()) { "an off camera takes nothing" }

    val on = BuiltinConnection(tools, setOf(BuiltinService.CAMERA))
    check(on.tools().any { it.name == "camera_capture" }) { "an ON camera is listed" }
    val result = on.callWithImages("camera_capture", JsonObject())
    check(!result.failed && result.images.size == 1 && result.images[0].mime == "image/jpeg") { "one JPEG is attached" }
    check(result.text.contains("back camera") && result.text.contains("640x480") && result.text.contains("2023-11-14T")) { "text names facing, size and time: ${result.text}" }
    check(services.camera.facings.last() == Facing.BACK) { "back is the default" }
    on.callWithImages("camera_capture", argumentsWith("facing" to "front"))
    check(services.camera.facings.last() == Facing.FRONT) { "front is accepted" }
    for (bad in listOf("rear", "", "FRONT")) check(on.callWithImages("camera_capture", argumentsWith("facing" to bad)).failed) { "facing '$bad' is refused" }
    check(services.camera.facings.size == 2) { "refused arguments never reach the camera" }

    services.camera.denied = true
    check(on.call("camera_capture", JsonObject()) == ("Android permission not granted." to true)) { "denied permission" }
    services.camera.denied = false; services.camera.unavailable = true
    check(on.call("camera_capture", JsonObject()) == ("Open NodeLLM on the phone to use the camera." to true)) { "unavailable reason is shown" }
    services.camera.unavailable = false

    services.camera.photo = CapturedPhoto(jpegHeader + ByteArray(ToolImage.MAXIMUM_BYTES), 4000, 3000)
    check(on.callWithImages("camera_capture", JsonObject()).let { it.failed && it.images.isEmpty() }) { "a photo over 4 MiB is refused" }
    services.camera.photo = CapturedPhoto(byteArrayOf(1, 2, 3), 10, 10)
    check(on.callWithImages("camera_capture", JsonObject()).failed) { "bytes that are not a JPEG are refused" }
    services.camera.photo = CapturedPhoto(jpegHeader + 1, 0, 10)
    check(on.callWithImages("camera_capture", JsonObject()).failed) { "an invalid size is refused" }

    val host = BuiltinConnection(BuiltinTools.standard({ 0L }), BuiltinService.entries.toSet())
    check(host.call("camera_capture", JsonObject()) == ("Android permission not granted." to true)) { "the host default denies the camera" }
    val placeholder = BuiltinConnection(BuiltinTools.standard({ 0L }, sources = ServiceSources(services.calendar, services.contacts, services.location, services.network, services.permissions)), setOf(BuiltinService.CAMERA))
    check(placeholder.call("camera_capture", JsonObject()) == ("Not implemented on this platform yet" to true)) { "the placeholder says so" }
    println("Built-in camera checks passed: switch gating, facing argument, image attached with text, permission and unavailable paths, size and JPEG validation, host defaults")
}
