package nodellm.android

import nodellm.core.*
import nodellm.gateway.SettledTurn

/** Ints returned by nativeGenerate: tokens, reason, reuse, fallback, timings, major faults, prefill and decode major faults, prefix boundary (native/engine.hpp kGenerationStatsFields). */
internal const val NATIVE_GENERATION_FIELDS = 13

/**
 * Every generation option crossing the JNI boundary, marshalled once. The native reader looks the fields up by name
 * (native/generate-request-jni.cpp): renaming a field here requires the same change there.
 */
internal class NativeGenerateRequest(
    @JvmField val maximumTokens: Int, @JvmField val temperature: Float, @JvmField val topP: Float,
    @JvmField val tools: ByteArray, @JvmField val thinking: Boolean,
    @JvmField val topK: Int, @JvmField val minP: Float, @JvmField val repeatPenalty: Float, @JvmField val repeatLastN: Int,
    @JvmField val seed: Long, @JvmField val reasoningBudget: Int, @JvmField val cacheOwner: ByteArray,
    @JvmField val visualFormat: Int, @JvmField val presencePenalty: Float, @JvmField val frequencyPenalty: Float,
    @JvmField val dryMultiplier: Float, @JvmField val dryBase: Float, @JvmField val dryAllowedLength: Int,
    @JvmField val dryPenaltyLastN: Int, @JvmField val dryBreakers: ByteArray, @JvmField val structuredGrammar: ByteArray,
    @JvmField val prefillOnly: Boolean, @JvmField val prefillUntil: Int, @JvmField val toolCallOpening: ByteArray,
    /** Prepared PNG bytes in the order of the image markers of the prompt (native/image-parts.hpp); empty for text-only turns. */
    @JvmField val images: Array<ByteArray> = emptyArray(),
    /**
     * The latest request as the next turn of the chat renders it (no tail, notes or client wrapper) and its message index in the prompt;
     * the native side keeps a checkpoint where the two renderings stop sharing tokens (native/step-checkpoint.hpp). Index -1: none.
     */
    @JvmField val settledIndex: Int = -1, @JvmField val settledTurn: ByteArray = ByteArray(0)
) {
    companion object {
        /** Breakers are NUL-terminated items; split_breakers in the native code reverses this encoding. */
        /** [toolCallOpening] is the call opening a SHORT turn bans; null or empty bans nothing. */
        fun of(parameters: GenerationParameters, tools: ByteArray, thinking: Boolean, reasoningBudget: Int, toolCallOpening: String?, images: List<ImageInput> = emptyList(), settled: SettledTurn? = null) = NativeGenerateRequest(
            maximumTokens = parameters.maximumTokens, temperature = parameters.temperature.toFloat(), topP = parameters.topP.toFloat(),
            tools = tools, thinking = thinking, topK = parameters.topK, minP = parameters.minP.toFloat(),
            repeatPenalty = parameters.repeatPenalty.toFloat(), repeatLastN = parameters.repeatLastN,
            seed = parameters.seed ?: -1L, reasoningBudget = reasoningBudget, cacheOwner = parameters.cacheOwner.toByteArray(),
            visualFormat = parameters.visualOutputFormat.nativeCode, presencePenalty = parameters.presencePenalty.toFloat(),
            frequencyPenalty = parameters.frequencyPenalty.toFloat(), dryMultiplier = parameters.dryMultiplier.toFloat(),
            dryBase = parameters.dryBase.toFloat(), dryAllowedLength = parameters.dryAllowedLength,
            dryPenaltyLastN = parameters.dryPenaltyLastN,
            dryBreakers = parameters.sequenceBreakers.joinToString("") { "$it\u0000" }.toByteArray(),
            structuredGrammar = parameters.structuredGrammar.toByteArray(Charsets.UTF_8), prefillOnly = parameters.prefillOnly,
            prefillUntil = parameters.prefillUntil,
            toolCallOpening = (toolCallOpening ?: "").toByteArray(Charsets.UTF_8),
            images = images.map { it.png() }.toTypedArray(), settledIndex = settled?.index ?: -1, settledTurn = settled?.content ?: ByteArray(0))
    }
}
