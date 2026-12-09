package nodellm.gateway

import com.google.gson.JsonObject
import nodellm.core.*

object SamplingJson {
    /** Internal parameter name to public name for this endpoint, from [mapping] (public to internal). A key the client
     *  sent wins over an alias that is merely the default, so messages name the field the client used. */
    fun publicNames(data: JsonObject, mapping: Map<String, String>): Map<String, String> {
        val names = LinkedHashMap<String, String>()
        for ((source, target) in mapping) if (data.has(source) || target !in names) names[target] = source
        return names
    }

    private fun ranges(shown: (String) -> String) = "Sampling values are out of range: temperature 0 to 2, ${shown("topP")} above 0 up to 1, " +
        "${shown("topK")} 0 to 10000, ${shown("minP")} 0 to 1, ${shown("repeatPenalty")} 0.1 to 2, ${shown("repeatLastN")} 0 to 8192, " +
        "${shown("seed")} 0 to 4294967294, ${shown("presencePenalty")} and ${shown("frequencyPenalty")} -2 to 2, " +
        "${shown("dryMultiplier")} 0 to 5, ${shown("dryBase")} 1 to 4, ${shown("dryAllowedLength")} 1 to 20, " +
        "${shown("dryPenaltyLastN")} -1 to ${RuntimeLimits.MAX_CONTEXT}, ${shown("sequenceBreakers")} at most 8 strings of 1 to 16 characters."

    /** [names] gives the public name per internal key, so messages name the field the client sent. */
    fun parse(data: JsonObject, effort: Boolean = false, names: Map<String, String> = emptyMap()): GenerationParameters {
        Field.onlyKeys(data, SamplingSettings.fields + if (effort) setOf("thinkingEffort", "rollingContext") else emptySet())
        fun shown(name: String) = names[name] ?: name
        fun number(name: String, fallback: Double): Double {
            val value = data.get(name) ?: return fallback
            return Field.number(value, shown(name)).also { if (!it.isFinite()) throw InvalidField("\"${shown(name)}\" must be a finite number.") }
        }
        fun integer(name: String, fallback: Long): Long {
            val value = data.get(name) ?: return fallback
            Field.number(value, shown(name))
            return runCatching { value.asBigDecimal.longValueExact() }.getOrElse { throw InvalidField("\"${shown(name)}\" must be a whole number.") }
        }
        val seed = data.get("seed")?.takeUnless { it.isJsonNull }?.let { integer("seed",0) }
        val tokens = integer("maximumTokens",512); val topK = integer("topK",0); val lastN = integer("repeatLastN",64)
        Field.inRange(shown("maximumTokens"), tokens, 1L..RuntimeLimits.MAX_OUTPUT.toLong()); Field.inRange(shown("topK"), topK, 0L..10000L)
        Field.inRange(shown("repeatLastN"), lastN, 0L..8192L)
        // Out-of-Int values are clamped before the Int conversion so SamplingSettings rejects them instead of wrapping.
        fun int(name: String, fallback: Int): Int = integer(name, fallback.toLong()).coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
        val breakers = data.get("sequenceBreakers")?.takeUnless { it.isJsonNull }?.let { value ->
            if (Field.array(value, shown("sequenceBreakers")).size() > 8) throw InvalidField("\"${shown("sequenceBreakers")}\" accepts at most 8 entries.")
            value.asJsonArray.map { Field.string(it, shown("sequenceBreakers")) }
        } ?: SamplingSettings.DEFAULT_SEQUENCE_BREAKERS
        val thinking = data.get("thinkingEffort")?.let { Field.string(it, "thinkingEffort") } ?: "auto"
        val sampling = try { SamplingSettings(tokens.toInt(),number("temperature",0.7),number("topP",0.9),topK.toInt(),number("minP",0.0),
            number("repeatPenalty",1.0),lastN.toInt(),seed,number("presencePenalty",0.0),number("frequencyPenalty",0.0),
            number("dryMultiplier",0.0),number("dryBase",1.75),int("dryAllowedLength",2),int("dryPenaltyLastN",-1),breakers)
        } catch (error: InvalidField) { throw error } catch (_: IllegalArgumentException) { throw InvalidField(ranges(::shown)) }
        val rolling = data.get("rollingContext")?.let { Field.boolean(it, shown("rollingContext")) } ?: false
        return sampling.applyTo(GenerationParameters(thinkingEffort=thinking,rollingContext=rolling))
    }
    /** Optional fields absent from [data] keep the [stored] value (the effective preset the master saw): absent is not a default. */
    fun preset(data: JsonObject, stored: ModelPreset? = null): ModelPreset {
        val fields = JsonFields(data.toString().toByteArray(),setOf("contextSize","threads","systemPrompt","generation"),setOf("kvCache","kvValueCache","automatic","streaming","automaticThreads","batchThreads","batchSize","microBatchSize","weightsInRam"))
        val automaticThreads = data.get("automaticThreads")?.also { require(it.isJsonPrimitive && it.asJsonPrimitive.isBoolean) }?.asBoolean ?: stored?.automaticThreads ?: false
        val batchThreads = if (fields.has("batchThreads")) fields.int("batchThreads") else stored?.batchThreads ?: 0
        val automatic = data.get("automatic")?.also { require(it.isJsonPrimitive && it.asJsonPrimitive.isBoolean) }?.asBoolean ?: stored?.automatic ?: false
        val streaming = data.get("streaming")?.also { require(it.isJsonPrimitive && it.asJsonPrimitive.isBoolean) }?.asBoolean ?: stored?.streaming ?: false
        val batchSize = if (fields.has("batchSize")) fields.int("batchSize") else stored?.batchSize ?: 0
        val microBatchSize = if (fields.has("microBatchSize")) fields.int("microBatchSize") else stored?.microBatchSize ?: 0
        val weightsInRam = data.get("weightsInRam")?.also { require(it.isJsonPrimitive && it.asJsonPrimitive.isBoolean) }?.asBoolean ?: stored?.weightsInRam ?: false
        val kvCache = if (fields.has("kvCache")) KvCacheMode.valueOf(fields.string("kvCache",16)) else stored?.kvCache ?: KvCacheMode.F16
        val kvValueCache = if (fields.has("kvValueCache")) fields.optionalValueCache() else stored?.kvValueCache
        return ModelPreset(fields.int("contextSize"),fields.int("threads"),fields.string("systemPrompt",8000),
            parse(data.getAsJsonObject("generation")).sampling, kvCache,automatic,streaming,automaticThreads,batchThreads,batchSize,microBatchSize,weightsInRam,kvValueCache).also { it.validate() }
    }
}
