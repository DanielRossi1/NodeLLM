package nodellm.gateway

/**
 * Conservative RAM estimate for one single-file diffusion load: file weights plus a resolution-scaled
 * activation/workspace allowance and a fixed margin for encoders, VAE decode and allocator slack.
 * Estimates only — the load gate compares it with measured free RAM and refuses instead of risking an OOM kill.
 */
object ImageMemory {
    fun estimate(weightsBytes: Long, family: String, width: Int, height: Int): Long {
        val pixels = width.toLong() * height
        val perPixel = if (family == "sdxl") 2600L else 2200L
        val activation = pixels * perPixel
        return weightsBytes + activation + FIXED_MARGIN
    }

    /** Smallest offered canvas per family: the size the load gate validates. */
    fun minimumSize(family: String): Pair<Int, Int> = 512 to 512

    /** Default canvas per family: the first size the web offers (web/image-params.js SIZES); null for a family without a known default. */
    fun defaultSize(family: String): Pair<Int, Int>? = when (family) { "sd1" -> 512 to 512; "sdxl" -> 1024 to 1024; else -> null }

    private const val FIXED_MARGIN = 512L * 1024 * 1024
}
