package nodellm.gateway

import kotlin.math.max
import kotlin.math.roundToInt

/** Bounds applied to an uploaded image before any bitmap is allocated; [targetSide] is the long side of the prepared copy. */
data class ImageLimits(val bytes: Long = 12L shl 20, val maxPixels: Long = 40_000_000L, val maxSide: Int = 16_384,
                       val targetSide: Int = 1024) {
    init { require(bytes > 0 && maxPixels > 0 && maxSide > 0 && targetSide in 64..maxSide) { "Invalid image limits." } }
}

/** Outcome of image preparation: stored size, the oriented source size and the EXIF orientation that was applied. */
data class PreparedImage(val width: Int, val height: Int, val sourceWidth: Int, val sourceHeight: Int, val orientation: Int) {
    val downscaled get() = width != sourceWidth || height != sourceHeight
}

/** Pure size policy shared by the platform decoders. */
object ImageGeometry {
    /** Reason the declared header is unacceptable, or null. Runs on the header numbers only, before decoding. */
    fun reject(width: Int, height: Int, fileBytes: Long, limits: ImageLimits): String? = when {
        width <= 0 || height <= 0 -> "The image has no readable dimensions."
        fileBytes > limits.bytes -> "The image exceeds ${limits.bytes shr 20} MiB."
        width > limits.maxSide || height > limits.maxSide -> "The image side exceeds ${limits.maxSide} pixels."
        width.toLong() * height > limits.maxPixels -> "The image exceeds ${limits.maxPixels / 1_000_000} megapixels."
        else -> null
    }

    /** EXIF orientations 5 to 8 swap the axes. */
    fun oriented(width: Int, height: Int, orientation: Int): Pair<Int, Int> =
        if (orientation in 5..8) height to width else width to height

    /** Output size keeping the aspect ratio with the long side at most [targetSide]; never upscales. */
    fun fit(width: Int, height: Int, targetSide: Int): Pair<Int, Int> {
        val longSide = max(width, height)
        if (longSide <= targetSide) return width to height
        val scale = targetSide.toDouble() / longSide
        return max(1, (width * scale).roundToInt()) to max(1, (height * scale).roundToInt())
    }

    /** Largest power-of-two subsampling that keeps the decoded long side at least [targetSide]. */
    fun sampleSize(width: Int, height: Int, targetSide: Int): Int {
        var sample = 1
        while (max(width, height) / (sample * 2) >= targetSide) sample *= 2
        return sample
    }
}
