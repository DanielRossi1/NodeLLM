package nodellm.core

/**
 * RAM an attached vision projector adds to a load. An ESTIMATE fitted to one measured pair, never a guarantee:
 *   extra = projector file bytes + ENCODER_BASE_BYTES + ENCODER_BYTES_PER_IMAGE_TOKEN * image token cap.
 * Measured on the phone (Qwen3-VL-2B-Instruct Q4_K_M + mmproj Q8_0, context 2048, CPU): attaching raised the resident set by
 * 335 MiB (the 424 MiB file is mapped, not all touched), and the peak after image turns (VmHWM) was 2.16 GiB at a cap of 256
 * tokens and 2.32 GiB at 512, against 1.57 GiB resident for the text model alone. The peak minus the text model is 604 MiB at 256
 * and 768 MiB at 512: 0.625 MiB (640 KiB) per extra image token and a base of about 110 MiB over the 335 MiB attach cost. The file
 * size is charged in full (above the measured 335 MiB) as the safe side for other files. Other encoders may behave differently:
 * the master sees the measured numbers of the last attach next to this estimate.
 */
object ProjectorMemory {
    /** Image tokens per image the node allows by default (VisionRuntime.DEFAULT_IMAGE_TOKENS). */
    const val DEFAULT_IMAGE_TOKENS = 256
    const val ENCODER_BASE_BYTES = 110L shl 20
    const val ENCODER_BYTES_PER_IMAGE_TOKEN = 640L shl 10
    const val FORMULA = "projector file + 110 MiB + 0.625 MiB per image token (cap)"

    fun encoderMarginBytes(imageTokenCap: Int): Long {
        require(imageTokenCap in 16..4096)
        return ENCODER_BASE_BYTES + ENCODER_BYTES_PER_IMAGE_TOKEN * imageTokenCap
    }
    fun extraBytes(projectorBytes: Long, imageTokenCap: Int = DEFAULT_IMAGE_TOKENS): Long {
        require(projectorBytes > 0)
        return Math.addExact(projectorBytes, encoderMarginBytes(imageTokenCap))
    }

    /** Verdict of a text-only [memory] view (ModelMemory.assessment or ModelFit.assess) plus the projector; images need resident weights. */
    fun assess(memory: Map<String, Any?>, projectorBytes: Long, imageTokenCap: Int = DEFAULT_IMAGE_TOKENS): Map<String, Any?> {
        val extra = extraBytes(projectorBytes, imageTokenCap)
        val budget = memory["budgetBytes"] as? Long
        val required = (memory["estimatedRequiredBytes"] as? Long)?.let { runCatching { Math.addExact(it, extra) }.getOrNull() }
        val fit = when {
            memory["streamed"] == true || (memory["placement"] ?: "RESIDENT") != "RESIDENT" -> "STREAMED"
            required == null || budget == null -> "UNKNOWN"
            required > budget -> "INSUFFICIENT"
            else -> "LIKELY_FITS"
        }
        return mapOf("projectorBytes" to projectorBytes, "encoderMarginBytes" to encoderMarginBytes(imageTokenCap), "extraBytes" to extra,
            "imageTokenCap" to imageTokenCap, "requiredWithProjectorBytes" to required, "budgetBytes" to budget, "fit" to fit,
            "formula" to FORMULA, "estimate" to true)
    }
}
