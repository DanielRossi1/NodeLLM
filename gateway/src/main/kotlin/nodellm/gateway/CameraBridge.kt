package nodellm.gateway

import java.time.Instant

/** Which camera takes the photo. */
enum class Facing(val wireName: String) { BACK("back"), FRONT("front") }

/** One JPEG photo with its pixel size. */
class CapturedPhoto(val jpegBytes: ByteArray, val width: Int, val height: Int)

/**
 * The phone camera, used only during one tool call and only while the app is open on the phone. Throws
 * [ServicePermissionDenied] without the camera permission and [ServiceUnavailable] when the phone has no such camera,
 * the camera is in use, or the app is not in front.
 */
interface CameraSource {
    fun capture(facing: Facing): CapturedPhoto

    companion object {
        /** Placeholder until a platform implements the source; every call answers that the device cannot provide it. */
        val UNIMPLEMENTED: CameraSource = object : CameraSource {
            override fun capture(facing: Facing): CapturedPhoto = throw ServiceUnavailable(NOT_IMPLEMENTED_ON_PLATFORM)
        }
    }
}

/** The camera_capture tool: one photo per call, returned as an image next to a short text. Nothing is recorded or kept by the bridge. */
internal object CameraBridge {
    fun tool(source: CameraSource, clock: () -> Long) = BuiltinTool.withImages("camera_capture",
        "Takes one photo with the phone camera now, only while NodeLLM is open on the phone. The master approves each call. Use to see the surroundings. Not for video.",
        """{"type":"object","properties":{"facing":{"type":"string","enum":["back","front"],"description":"Which camera; default back"}}}""",
        BuiltinService.CAMERA) { arguments ->
        val facing = facing(arguments)
        val photo = source.capture(facing)
        require(photo.width > 0 && photo.height > 0) { "The camera returned an invalid photo size" }
        val image = ToolImage.of(photo.jpegBytes, "image/jpeg")
        ToolOutput("Photo from the ${facing.wireName} camera, ${photo.width}x${photo.height} px, taken at ${Instant.ofEpochMilli(clock())}. The image is attached.", listOf(image))
    }

    internal fun facing(arguments: com.google.gson.JsonObject): Facing {
        if (arguments.get("facing") == null) return Facing.BACK
        val name = BuiltinToolSet.string(arguments, "facing", 8)
        return Facing.entries.find { it.wireName == name } ?: throw IllegalArgumentException("facing must be back or front")
    }
}
