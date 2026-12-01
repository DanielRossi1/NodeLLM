package nodellm.core

fun main() {
    val master = Identity("master", "native", Role.MASTER, emptySet())
    var saved = emptyList<KeyRecord>()
    val keys = KeyRegistry(persist = { saved = it })
    val issued = keys.issue(master, Channel.NATIVE, "client", setOf("inference:submit"),
        ClientSettings(maximumTokens = 16, dailyTokenLimit = 20, priority = PriorityLevel.HIGH.weight))
    val identity = keys.authenticate(issued.secret)!!
    check(KeyRegistry(saved).details(master, Channel.NATIVE).single().second.priority == PriorityLevel.HIGH.weight)
    check(runCatching { keys.reserve(identity, 17) }.exceptionOrNull() is UsageLimit)
    val lease = keys.reserve(identity, 16)
    check(runCatching { keys.reserve(identity, 5) }.exceptionOrNull() is UsageLimit)
    lease.finish(GenerationOutcome(FinishReason.STOP, 10, 4)); lease.finish(null)
    var usage = keys.details(master, Channel.NATIVE).single().second
    check(usage.usedTokens == 4L && usage.promptTokens == 10L && usage.completionTokens == 4L && usage.requestCount == 1L)
    keys.reserve(identity, 16).finish(GenerationOutcome(FinishReason.CANCELLED, 0, 0))
    check(keys.details(master, Channel.NATIVE).single().second.usedTokens == 4L)
    usage = usage.copy(expiresAt = System.currentTimeMillis() - 1)
    keys.configure(master, Channel.NATIVE, identity.clientId, usage)
    check(keys.authenticate(issued.secret) == null)
    check(!KeyRegistry(saved).active(identity))
    check(runCatching { keys.configure(identity, Channel.HTTP, identity.clientId, usage) }.isFailure)
    for (reserved in listOf("master", "native-master", "phone-user"))
        check(runCatching { keys.issue(master, Channel.NATIVE, reserved, setOf("inference:submit")) }.isFailure)
    println("Client checks passed: metadata persistence, expiry/revocation, token reservation/settlement, quotas, reserved identities")
}
