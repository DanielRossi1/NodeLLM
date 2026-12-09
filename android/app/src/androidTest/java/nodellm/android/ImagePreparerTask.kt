package nodellm.android

import android.app.Instrumentation
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.ExifInterface
import nodellm.gateway.DocumentRejected
import nodellm.gateway.ImageLimits
import java.io.File
import java.util.UUID

/** Test task "imagepreparer": runs the real image preparer over generated cache fixtures; touches no node state, model or user data. */
object ImagePreparerTask {
    fun run(instrumentation: Instrumentation): Map<String, Any?> {
        val context = instrumentation.targetContext
        val dir = File(context.cacheDir, "image-preparer-${UUID.randomUUID()}").apply { mkdirs() }
        val report = linkedMapOf<String, Any?>()
        try { ImagePreparerFixtures(dir, context).run(report) } finally { dir.deleteRecursively() }
        report["scope"] = "Preparer only: no vision runtime, no model inference, no node attachment store"
        return report
    }
}

internal class ImagePreparerFixtures(private val dir: File, context: android.content.Context) {
    private val preparer = AndroidAttachmentPreparer(context)
    private val limits = ImageLimits()

    private fun write(name: String, bitmap: Bitmap, format: Bitmap.CompressFormat) = dir.resolve(name).also {
        it.outputStream().use { out -> bitmap.compress(format, 100, out) }
    }
    private fun split(width: Int, height: Int) = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { bitmap ->
        for (x in 0 until width) for (y in 0 until height) bitmap.setPixel(x, y, if (x < width / 2) Color.RED else Color.BLUE)
    }
    private fun rejected(file: File, expect: String): String {
        val reason = runCatching { preparer.image(file, dir.resolve("out.png"), limits) }.exceptionOrNull()
        check(reason is DocumentRejected && reason.message!!.contains(expect, ignoreCase = true)) { "${file.name}: $reason" }
        return reason.message!!
    }
    private fun near(actual: Int, expected: Int) = Color.red(actual).let { Math.abs(it - Color.red(expected)) < 24 } &&
        Math.abs(Color.blue(actual) - Color.blue(expected)) < 24 && Math.abs(Color.green(actual) - Color.green(expected)) < 24

    fun run(report: MutableMap<String, Any?>) {
        val out = dir.resolve("out.png")
        // Declared 60000x60000 in a tiny file: rejected from the header, no bitmap allocated.
        val huge = write("huge.png", Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888), Bitmap.CompressFormat.PNG)
        huge.writeBytes(huge.readBytes().also { b -> byteArrayOf(0, 0, 0xEA.toByte(), 0x60).let { it.copyInto(b, 16); it.copyInto(b, 20) } })
        report["declaredHuge"] = rejected(huge, "16384")
        // EXIF 6 (rotate 90 clockwise): 80x40 left red / right blue becomes 40x80 top red / bottom blue.
        val jpeg = write("rot.jpg", split(80, 40), Bitmap.CompressFormat.JPEG)
        ExifInterface(jpeg.path).apply { setAttribute(ExifInterface.TAG_ORIENTATION, "6"); saveAttributes() }
        val rotated = preparer.image(jpeg, out, limits)
        check(rotated.width == 40 && rotated.height == 80 && rotated.orientation == 6) { rotated }
        val rotatedBitmap = BitmapFactory.decodeFile(out.path)
        check(rotatedBitmap.width == 40 && rotatedBitmap.height == 80 && near(rotatedBitmap.getPixel(20, 10), Color.RED) &&
            near(rotatedBitmap.getPixel(20, 70), Color.BLUE)) { "EXIF rotation not applied" }
        report["exif6"] = "80x40 -> 40x80, red on top"
        // Transparent PNG is flattened onto white; output has no alpha.
        val clear = write("alpha.png", Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888), Bitmap.CompressFormat.PNG)
        preparer.image(clear, out, limits)
        val flat = BitmapFactory.decodeFile(out.path)
        check(flat.getPixel(8, 8) == Color.WHITE) { "alpha not flattened" }
        report["alphaFlattened"] = true
        // Large photo is downscaled with the aspect ratio kept, and the target side is configurable.
        val big = write("big.png", split(4000, 3000), Bitmap.CompressFormat.PNG)
        val scaled = preparer.image(big, out, limits)
        check(scaled.width == 1024 && scaled.height == 768 && scaled.sourceWidth == 4000 && scaled.downscaled) { scaled }
        val small = preparer.image(big, out, limits.copy(targetSide = 256))
        check(small.width == 256 && small.height == 192) { small }
        report["downscale"] = "4000x3000 -> 1024x768 and 256x192"
        // A small image is never upscaled.
        check(preparer.image(clear, out, limits).width == 16)
        // Truncated files keep a valid header but must be refused (Android would otherwise decode a partial JPEG).
        for (source in listOf(jpeg, big)) {
            val cut = dir.resolve("cut-${source.name}").apply { writeBytes(source.readBytes().let { it.copyOf(it.size - 16) }) }
            report["truncated-${source.extension}"] = rejected(cut, "truncated")
            val half = dir.resolve("half-${source.name}").apply { writeBytes(source.readBytes().let { it.copyOf(it.size / 2) }) }
            report["halfCut-${source.extension}"] = rejected(half, "damaged")
        }
        report["notImage"] = rejected(dir.resolve("text.png").apply { writeText("plain text") }, "header")
        // Pixel cap below the declared size is rejected before decoding.
        report["pixelCap"] = runCatching { preparer.image(big, out, limits.copy(maxPixels = 1_000_000)) }.exceptionOrNull()!!.message!!
        check(report["pixelCap"].toString().contains("megapixels"))
    }
}
