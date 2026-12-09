package nodellm.core

/** Client-visible sampling controls. Defaults keep presence, frequency and DRY neutral (DRY off when [dryMultiplier] is 0). */
data class SamplingSettings(val maximumTokens: Int = 512, val temperature: Double = 0.7, val topP: Double = 0.9,
                            val topK: Int = 0, val minP: Double = 0.0, val repeatPenalty: Double = 1.0,
                            val repeatLastN: Int = 64, val seed: Long? = null,
                            val presencePenalty: Double = 0.0, val frequencyPenalty: Double = 0.0,
                            val dryMultiplier: Double = 0.0, val dryBase: Double = 1.75, val dryAllowedLength: Int = 2,
                            /** -1 means the whole context window; 0 disables the DRY penalty. */
                            val dryPenaltyLastN: Int = -1, val sequenceBreakers: List<String> = DEFAULT_SEQUENCE_BREAKERS) {
    init {
        require(maximumTokens in 1..RuntimeLimits.MAX_OUTPUT && temperature.isFinite() && temperature in 0.0..2.0)
        require(topP.isFinite() && topP.toFloat() > 0 && topP <= 1 && topK in 0..10000)
        require(minP.isFinite() && minP in 0.0..1.0 && repeatPenalty.isFinite() && repeatPenalty in 0.1..2.0)
        require(repeatLastN in 0..8192 && (seed == null || seed in 0..4294967294L))
        require(presencePenalty.isFinite() && presencePenalty in -2.0..2.0 && frequencyPenalty.isFinite() && frequencyPenalty in -2.0..2.0)
        require(dryMultiplier.isFinite() && dryMultiplier in 0.0..5.0 && dryBase.isFinite() && dryBase in 1.0..4.0)
        require(dryAllowedLength in 1..20 && dryPenaltyLastN in -1..RuntimeLimits.MAX_CONTEXT)
        require(sequenceBreakers.size <= 8 && sequenceBreakers.all { it.isNotEmpty() && it.length <= 16 && '\u0000' !in it })
    }
    fun applyTo(parameters: GenerationParameters) = parameters.copy(maximumTokens=maximumTokens,temperature=temperature,
        topP=topP,topK=topK,minP=minP,repeatPenalty=repeatPenalty,repeatLastN=repeatLastN,seed=seed,
        presencePenalty=presencePenalty,frequencyPenalty=frequencyPenalty,dryMultiplier=dryMultiplier,dryBase=dryBase,
        dryAllowedLength=dryAllowedLength,dryPenaltyLastN=dryPenaltyLastN,sequenceBreakers=sequenceBreakers)
    /** Preset values apply unless the request supplied the same field; supplied values are never overwritten. */
    fun defaultsFor(parameters: GenerationParameters, supplied: Set<String>, tokenLimit: Int): GenerationParameters {
        val current = parameters.sampling
        fun <T> pick(name: String, preset: T, requested: T): T = if (name in supplied) requested else preset
        return SamplingSettings(
            pick("maximumTokens", minOf(maximumTokens,tokenLimit), current.maximumTokens), pick("temperature", temperature, current.temperature),
            pick("topP", topP, current.topP), pick("topK", topK, current.topK), pick("minP", minP, current.minP),
            pick("repeatPenalty", repeatPenalty, current.repeatPenalty), pick("repeatLastN", repeatLastN, current.repeatLastN),
            pick("seed", seed, current.seed), pick("presencePenalty", presencePenalty, current.presencePenalty),
            pick("frequencyPenalty", frequencyPenalty, current.frequencyPenalty), pick("dryMultiplier", dryMultiplier, current.dryMultiplier),
            pick("dryBase", dryBase, current.dryBase), pick("dryAllowedLength", dryAllowedLength, current.dryAllowedLength),
            pick("dryPenaltyLastN", dryPenaltyLastN, current.dryPenaltyLastN), pick("sequenceBreakers", sequenceBreakers, current.sequenceBreakers),
        ).applyTo(parameters)
    }
    /** Opt-in speed preset: truncates the candidate list to [SPEED_TOP_K] before top-p, so the sampler no longer sorts the
     *  whole vocabulary on every token. Changes sampled output (not greedy output); an explicit topK is kept. Never applied by default. */
    fun withSpeedTopK() = if (topK == 0) copy(topK = SPEED_TOP_K) else this
    companion object {
        const val SPEED_TOP_K = 96
        val DEFAULT_SEQUENCE_BREAKERS = listOf("\n", ":", "\"", "*")
        val fields = setOf("maximumTokens","temperature","topP","topK","minP","repeatPenalty","repeatLastN","seed",
            "presencePenalty","frequencyPenalty","dryMultiplier","dryBase","dryAllowedLength","dryPenaltyLastN","sequenceBreakers")
    }
}
