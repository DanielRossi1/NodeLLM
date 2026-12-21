package nodellm.gateway

fun main() {
    check("privacy switch" in CameraMessages.DISABLED && "Quick settings" in CameraMessages.DISABLED && "device policy" in CameraMessages.DISABLED) { "the disabled text names the privacy switch and the policy" }
    check(CameraMessages.IN_USE == "The camera is in use by another app.")
    val source = java.io.File("android/app/src/main/java/nodellm/android/AndroidCameraSource.kt").takeIf { it.isFile }?.readText()
    check(source == null || (!source.contains("disabled by a device policy") && source.contains("CameraMessages.DISABLED"))) { "the camera source uses the shared texts" }
    println("Camera message checks passed")
}
