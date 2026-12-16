package nodellm.gateway

/** One text-to-image request; the same shape serves the chat template and the standard images endpoint. */
data class ImageGenerationRequest(
    val prompt: String,
    val negativePrompt: String = "",
    val width: Int = 512,
    val height: Int = 512,
    val steps: Int = 20,
    val cfgScale: Double = 7.0,
    val seed: Long = -1,
    val sampler: String = "euler_a",
    val scheduler: String = "auto",
) {
    fun validate() {
        require(prompt.isNotBlank() && prompt.length <= 1000 && '\u0000' !in prompt) { "A prompt of 1 to 1000 characters is required." }
        require(negativePrompt.length <= 1000 && '\u0000' !in negativePrompt) { "The negative prompt is too long." }
        require(width in 64..1024 && height in 64..1024 && width % 64 == 0 && height % 64 == 0) { "Width and height must be multiples of 64 between 64 and 1024." }
        require(steps in 1..50) { "Steps must be between 1 and 50." }
        require(cfgScale.isFinite() && cfgScale in 1.0..30.0) { "CFG scale must be between 1 and 30." }
        require(seed >= -1) { "Seed must be -1 (random) or a non-negative integer." }
        require(sampler in SAMPLERS) { "Unknown sampler: $sampler" }
        require(scheduler in SCHEDULERS) { "Unknown scheduler: $scheduler" }
    }

    /** The seed actually used: -1 draws a fresh non-negative one at submission time. */
    fun resolvedSeed(random: () -> Long): Long = if (seed >= 0) seed else random() and Long.MAX_VALUE

    companion object {
        val SAMPLERS = setOf("euler", "euler_a", "heun", "dpm2", "dpm++2s_a", "dpm++2m", "dpm++2mv2", "ipndm", "lcm", "ddim_trailing", "res_multistep", "lms")
        val SCHEDULERS = setOf("auto", "discrete", "karras", "exponential", "ays", "sgm_uniform", "simple", "smoothstep", "kl_optimal", "lcm")
    }
}

/** The loaded diffusion model as clients may see it. */
data class ImageModelInfo(val id: String, val name: String, val family: String)

/** Runtime for one loaded diffusion model; the Android implementation wraps stable-diffusion.cpp. */
interface ImageBackend {
    val loaded: ImageModelInfo?
    /** Generates one PNG and returns its bytes; progress reports completed/total sampling steps. */
    fun generate(request: ImageGenerationRequest, cancelled: () -> Boolean, onProgress: (Int, Int) -> Unit): ByteArray
    /** Interrupts the running generation as soon as possible; harmless when idle. */
    fun cancel()
}
