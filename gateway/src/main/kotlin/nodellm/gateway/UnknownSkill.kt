package nodellm.gateway

/**
 * A skill name that is not in the caller's list. It is client-safe on purpose: the model receives the requested name and
 * the valid names, so it can retry with one of them instead of getting a generic "Tool failed.".
 */
internal class UnknownSkill(name: String, available: List<String>) :
    RuntimeException("Unknown skill: ${name.take(64)}. Available skills: ${available.take(MAX_LISTED).joinToString(", ").ifEmpty { "none" }}."),
    ClientSafeFailure {
    override val clientMessage: String get() = message.orEmpty()

    private companion object {
        const val MAX_LISTED = 32
    }
}
