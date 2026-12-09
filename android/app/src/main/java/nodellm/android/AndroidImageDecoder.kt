package nodellm.android

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import nodellm.gateway.DocumentRejected
import nodellm.gateway.ImageExif
import nodellm.gateway.ImageGeometry
import nodellm.gateway.ImageHeader
import nodellm.gateway.ImageLimits
import nodellm.gateway.PreparedImage
import java.io.File
import java.io.FileOutputStream

/** Bounded image decode: header limits, then sampled decode, EXIF orientation, alpha flattened onto white, long-side downscale, PNG without metadata. */
object AndroidImageDecoder {
    fun prepare(file: File, output: File, limits: ImageLimits): PreparedImage {
        val header = ImageHeader.size(file) ?: throw DocumentRejected("The image header is missing or damaged.")
        ImageGeometry.reject(header.width, header.height, file.length(), limits)?.let { throw DocumentRejected(it) }
        if (!ImageHeader.complete(file)) throw DocumentRejected("The image file is truncated or damaged.")
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeFile(file.path, it) }
        if (bounds.outWidth != header.width || bounds.outHeight != header.height)
            throw DocumentRejected("The image header does not match its content.")
        val orientation = ImageExif.orientation(file)
        val (orientedWidth, orientedHeight) = ImageGeometry.oriented(header.width, header.height, orientation)
        val (width, height) = ImageGeometry.fit(orientedWidth, orientedHeight, limits.targetSide)
        val sampled = try {
            val options = BitmapFactory.Options().apply {
                inSampleSize = ImageGeometry.sampleSize(header.width, header.height, limits.targetSide)
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            BitmapFactory.decodeFile(file.path, options)
        } catch (_: OutOfMemoryError) { throw DocumentRejected("Not enough memory to decode the image.") }
            ?: throw DocumentRejected("The image could not be decoded.")
        val result = try { render(sampled, orientation, width, height) } finally { sampled.recycle() }
        try {
            FileOutputStream(output).use { stream ->
                check(result.compress(Bitmap.CompressFormat.PNG, 100, stream)) { "PNG encoding failed." }
                stream.fd.sync()
            }
        } finally { result.recycle() }
        return PreparedImage(width, height, orientedWidth, orientedHeight, orientation)
    }

    private fun render(source: Bitmap, orientation: Int, width: Int, height: Int): Bitmap {
        val matrix = orientationMatrix(orientation)
        val box = RectF(0f, 0f, source.width.toFloat(), source.height.toFloat()).also { matrix.mapRect(it) }
        matrix.postTranslate(-box.left, -box.top)
        matrix.postScale(width / box.width(), height / box.height())
        val out = try { Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888) }
            catch (_: OutOfMemoryError) { throw DocumentRejected("Not enough memory to prepare the image.") }
        Canvas(out).apply { drawColor(Color.WHITE); drawBitmap(source, matrix, Paint(Paint.FILTER_BITMAP_FLAG)) }
        return out
    }

    /** Standard EXIF orientation transforms, applied to the unscaled source. */
    private fun orientationMatrix(orientation: Int) = Matrix().apply {
        when (orientation) {
            2 -> postScale(-1f, 1f)
            3 -> postRotate(180f)
            4 -> postScale(1f, -1f)
            5 -> { postRotate(90f); postScale(-1f, 1f) }
            6 -> postRotate(90f)
            7 -> { postRotate(-90f); postScale(-1f, 1f) }
            8 -> postRotate(-90f)
        }
    }
}
