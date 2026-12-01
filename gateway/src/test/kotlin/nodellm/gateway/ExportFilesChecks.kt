package nodellm.gateway

import com.google.gson.JsonObject
import java.util.Base64

/** Files the page hands to the phone for saving or sharing (17 October): inert types, plain names, bounded size, real PNGs. */
fun main() {
    val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3)
    fun message(action: String = "share", name: String = "Vendite 2026", mime: String = "image/png", bytes: ByteArray = png, data: String? = null) =
        JsonObject().apply { addProperty("action", action); addProperty("name", name); addProperty("mime", mime); addProperty("data", data ?: Base64.getEncoder().encodeToString(bytes)) }
    val shared = ExportFiles.parse(message())
    check(shared.share && shared.name == "Vendite 2026.png" && shared.mime == "image/png" && shared.bytes.contentEquals(png))
    check(!ExportFiles.parse(message("save", "pagina.html", "text/html", "<p>ok</p>".toByteArray())).share)
    check(ExportFiles.parse(message(name = "../../data/secret.json")).name == "datasecret.png") { "no path separators or other extensions" }
    check(ExportFiles.parse(message(name = ".hidden")).name == "nodellm.png" && ExportFiles.parse(message(name = "Città è già")).name == "Città è già.png")
    for ((bad, reason) in listOf(message(action = "open") to "action", message(mime = "application/vnd.android.package-archive") to "type",
            message(bytes = "not a png".toByteArray()) to "png magic", message(data = "%%%") to "base64", message(bytes = ByteArray(0)) to "empty",
            message(mime = "text/plain", bytes = ByteArray(ExportFiles.MAXIMUM_BYTES + 1)) to "size"))
        check(runCatching { ExportFiles.parse(bad) }.exceptionOrNull() is IllegalArgumentException) { "refused: $reason" }
    println("Export file checks passed: save/share actions, inert types only, plain names, PNG signature, base64 and 8 MiB bounds")
}
