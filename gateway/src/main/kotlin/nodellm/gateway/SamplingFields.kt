package nodellm.gateway

/** Snake_case request names of the penalty and DRY controls, shared by the chat-completions-style endpoints. Values are validated by SamplingSettings. */
object SamplingFields {
    val extensions: Map<String, String> = mapOf("presence_penalty" to "presencePenalty", "frequency_penalty" to "frequencyPenalty",
        "dry_multiplier" to "dryMultiplier", "dry_base" to "dryBase", "dry_allowed_length" to "dryAllowedLength",
        "dry_penalty_last_n" to "dryPenaltyLastN", "dry_sequence_breakers" to "sequenceBreakers")
}
