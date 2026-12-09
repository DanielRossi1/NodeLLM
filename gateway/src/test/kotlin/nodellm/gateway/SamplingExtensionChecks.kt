package nodellm.gateway

import nodellm.core.*

/** Regression checks for presence/frequency penalties and DRY controls: parsing, range rejection, preset defaults. */
fun main() {
    val body = """{"model":"fixture","messages":[{"role":"user","content":"Hi"}],"presence_penalty":0.5,"frequency_penalty":-1.25,
        "dry_multiplier":0.8,"dry_base":2,"dry_allowed_length":3,"dry_penalty_last_n":128,"dry_sequence_breakers":["\n","::"]}"""
    val parsed = CompletionRequest.parse(body.toByteArray()).generation.parameters
    check(parsed.presencePenalty == 0.5 && parsed.frequencyPenalty == -1.25 && parsed.dryMultiplier == 0.8 && parsed.dryBase == 2.0)
    check(parsed.dryAllowedLength == 3 && parsed.dryPenaltyLastN == 128 && parsed.sequenceBreakers == listOf("\n", "::"))

    val neutral = CompletionRequest.parse("""{"model":"fixture","messages":[{"role":"user","content":"Hi"}],"presence_penalty":0}""".toByteArray())
        .generation.parameters
    check(neutral.presencePenalty == 0.0 && neutral.dryMultiplier == 0.0 && neutral.dryBase == 1.75 && neutral.dryAllowedLength == 2)
    check(neutral.dryPenaltyLastN == -1 && neutral.sequenceBreakers == SamplingSettings.DEFAULT_SEQUENCE_BREAKERS)
    check(GenerationParameters().dryMultiplier == 0.0 && GenerationParameters().sampling.dryBase == 1.75)

    val rejected = listOf("\"presence_penalty\":2.5", "\"frequency_penalty\":-3", "\"presence_penalty\":\"1\"",
        "\"dry_multiplier\":5.5", "\"dry_multiplier\":-0.1", "\"dry_base\":0.5", "\"dry_base\":4.5",
        "\"dry_allowed_length\":0", "\"dry_allowed_length\":21", "\"dry_allowed_length\":4294967297",
        "\"dry_penalty_last_n\":-2", "\"dry_penalty_last_n\":1048577",
        "\"dry_sequence_breakers\":[\"a\",\"b\",\"c\",\"d\",\"e\",\"f\",\"g\",\"h\",\"i\"]",
        "\"dry_sequence_breakers\":[\"\"]", "\"dry_sequence_breakers\":[\"12345678901234567\"]",
        "\"dry_sequence_breakers\":[\"a\\u0000b\"]", "\"dry_sequence_breakers\":\"\\n\"", "\"dry_sequence_breakers\":[1]")
    for (field in rejected) {
        val request = """{"model":"fixture","messages":[{"role":"user","content":"Hi"}],$field}"""
        check(runCatching { CompletionRequest.parse(request.toByteArray()) }.isFailure) { "accepted $field" }
    }
    val camelRejected = listOf("\"presencePenalty\":2.5", "\"frequencyPenalty\":\"1\"", "\"dryMultiplier\":-1", "\"dryBase\":9",
        "\"dryAllowedLength\":0", "\"dryPenaltyLastN\":-2", "\"sequenceBreakers\":[\"\"]")
    for (field in camelRejected)
        check(runCatching { GenerationRequest.parse("""{"prompt":"Hi","parameters":{$field}}""".toByteArray()) }.isFailure) { "accepted parameter $field" }
    check(runCatching { SamplingSettings(presencePenalty = Double.NaN) }.isFailure)
    check(runCatching { SamplingSettings(dryMultiplier = Double.POSITIVE_INFINITY) }.isFailure)
    check(runCatching { SamplingSettings(sequenceBreakers = listOf("")) }.isFailure)

    val responses = ResponsesRequest.parse("""{"model":"fixture","input":"Hi","frequency_penalty":1,"dry_multiplier":1.5}""".toByteArray())
        .generation.parameters
    check(responses.frequencyPenalty == 1.0 && responses.dryMultiplier == 1.5)
    check(runCatching { ResponsesRequest.parse("""{"model":"fixture","input":"Hi","presence_penalty":3}""".toByteArray()) }.isFailure)

    val job = GenerationRequest.parse("""{"prompt":"Hi","parameters":{"presencePenalty":-2,"dryMultiplier":5,"sequenceBreakers":[]}}""".toByteArray())
    check(job.parameters.presencePenalty == -2.0 && job.parameters.dryMultiplier == 5.0 && job.parameters.sequenceBreakers.isEmpty())

    val preset = SamplingJson.preset(JsonInput.objectFrom("""{"contextSize":2048,"threads":1,"systemPrompt":"",
        "generation":{"temperature":0.2,"presencePenalty":0.4,"dryMultiplier":0.6,"dryAllowedLength":4}}""".toByteArray()))
    check(preset.generation.presencePenalty == 0.4 && preset.generation.dryMultiplier == 0.6 && preset.generation.dryAllowedLength == 4)
    check(preset.generation.dryBase == 1.75 && preset.generation.sequenceBreakers == SamplingSettings.DEFAULT_SEQUENCE_BREAKERS)
    val inherited = preset.generation.defaultsFor(GenerationParameters(), emptySet(), 4096).sampling
    check(inherited.presencePenalty == 0.4 && inherited.dryMultiplier == 0.6 && inherited.dryPenaltyLastN == -1)
    val overridden = preset.generation.defaultsFor(GenerationParameters(presencePenalty = 0.0, dryMultiplier = 0.0),
        setOf("presencePenalty", "dryMultiplier"), 4096).sampling
    check(overridden.presencePenalty == 0.0 && overridden.dryMultiplier == 0.0 && overridden.dryAllowedLength == 4)

    val legacy = com.google.gson.Gson().fromJson("""{"temperature":0.5,"repeatPenalty":1.1}""", SamplingSettings::class.java)
    check(legacy.dryBase == 1.75 && legacy.dryMultiplier == 0.0 && legacy.sequenceBreakers == SamplingSettings.DEFAULT_SEQUENCE_BREAKERS)
    println("Sampling extension checks passed: penalties and DRY parsing on chat, responses and jobs, range rejection, preset inheritance, legacy preset defaults")
}
