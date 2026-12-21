package nodellm.android

/**
 * How a camera JPEG becomes a picture whose pixels are upright. A vision model reads the pixels and ignores the EXIF orientation tag,
 * so a photo that is only tagged "rotated" reaches it sideways. A photo with a tag is therefore always turned and re-encoded, however
 * small it is; only a photo that needs no turn and fits the limit is passed through untouched. Pure logic, so it is checked on the host.
 */
internal object PhotoOrientation {
    /** Rotation in degrees (clockwise, applied first) and whether a horizontal mirror follows it. */
    data class Upright(val degrees: Int, val mirrored: Boolean) {
        val isIdentity: Boolean get() = degrees == 0 && !mirrored
    }

    /** What to do with one JPEG: pass it through, or decode, turn by [upright], scale by [scale] and encode again. */
    data class Plan(val upright: Upright, val scale: Float, val reencode: Boolean)

    // The EXIF orientation values of the standard (1 to 8).
    private const val ROTATE_90 = 6
    private const val ROTATE_180 = 3
    private const val ROTATE_270 = 8
    private const val FLIP_HORIZONTAL = 2
    private const val FLIP_VERTICAL = 4
    private const val TRANSPOSE = 5
    private const val TRANSVERSE = 7

    fun uprightFor(orientation: Int): Upright = when (orientation) {
        ROTATE_90 -> Upright(90, mirrored = false)
        ROTATE_180 -> Upright(180, mirrored = false)
        ROTATE_270 -> Upright(270, mirrored = false)
        FLIP_HORIZONTAL -> Upright(0, mirrored = true)
        FLIP_VERTICAL -> Upright(180, mirrored = true)
        TRANSPOSE -> Upright(90, mirrored = true)
        TRANSVERSE -> Upright(270, mirrored = true)
        else -> Upright(0, mirrored = false)
    }

    /** A JPEG of [size] bytes is returned as it is only when it needs no turn and fits [passthroughBytes]; a larger one is also halved. */
    fun plan(orientation: Int, size: Int, passthroughBytes: Int): Plan {
        val upright = uprightFor(orientation)
        val tooLarge = size > passthroughBytes
        return Plan(upright, if (tooLarge) 0.5f else 1f, reencode = tooLarge || !upright.isIdentity)
    }
}
