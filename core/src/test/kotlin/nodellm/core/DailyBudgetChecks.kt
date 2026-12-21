package nodellm.core

/** Daily budget across midnight, and request counting. Rule: a lease settled on a later day charges its actual tokens to the day of settlement. */
fun main() {
    val master = Identity("master", "native", Role.MASTER, emptySet())
    var now = 100L * KeyUsage.DAY_MILLIS + 5_000
    val keys = KeyRegistry(clock = { now })
    val issued = keys.issue(master, Channel.NATIVE, "anna", Scopes.user, ClientSettings(createdAt = now, dailyTokenLimit = 150, maximumTokens = 200))
    val anna = keys.authenticate(issued.secret)!!
    fun settings() = keys.details(master, Channel.NATIVE).single().second

    val overnight = keys.reserve(anna, 100)
    now += KeyUsage.DAY_MILLIS
    overnight.finish(GenerationOutcome(FinishReason.STOP, 8, 30))
    check(settings().usageDay == 101L && settings().usedTokens == 30L) { "yesterday's job is charged to today: ${settings()}" }
    check(runCatching { keys.reserve(anna, 130) }.exceptionOrNull() is UsageLimit) { "30 + 130 exceeds today's 150" }
    keys.reserve(anna, 120).finish(GenerationOutcome(FinishReason.STOP, 1, 120))
    check(settings().usedTokens == 150L)

    // A lease reserved yesterday while today's bucket already exists adds on top of it.
    now += KeyUsage.DAY_MILLIS
    val early = keys.reserve(anna, 50)
    now += KeyUsage.DAY_MILLIS
    val today = keys.reserve(anna, 20)
    early.finish(GenerationOutcome(FinishReason.STOP, 0, 40))
    check(settings().usedTokens == 60L && settings().usageDay == 103L) { "20 reserved + 40 late: ${settings()}" }
    today.finish(GenerationOutcome(FinishReason.STOP, 0, 5))
    check(settings().usedTokens == 45L) { "same-day settlement replaces the reservation: ${settings()}" }

    // A request that never entered the queue is not counted and returns its reservation.
    val before = settings()
    keys.reserve(anna, 30).refuse()
    check(settings().requestCount == before.requestCount && settings().usedTokens == before.usedTokens && settings().daily == before.daily) { settings().toString() }
    val counted = keys.reserve(anna, 30); counted.finish(GenerationOutcome(FinishReason.CANCELLED, 0, 0))
    check(settings().requestCount == before.requestCount + 1) { "an admitted request that is cancelled still counts" }
    // A client key sets its own limits within the validated bounds; the master has no record to set.
    keys.updateOwnLimits(anna, 10, 100L)
    check(settings().maximumTokens == 10 && settings().dailyTokenLimit == 100L) { "own limits apply: ${settings()}" }
    // The master's limits are a ceiling: a client may lower and raise back, never above them.
    check(runCatching { keys.updateOwnLimits(anna, 201, 100L) }.exceptionOrNull() is IllegalArgumentException) { "maximumTokens above the master's ceiling refused" }
    check(runCatching { keys.updateOwnLimits(anna, 10, 151L) }.exceptionOrNull() is IllegalArgumentException) { "dailyTokenLimit above the master's ceiling refused" }
    keys.updateOwnLimits(anna, 200, 150L)
    check(settings().maximumTokens == 200 && settings().dailyTokenLimit == 150L) { "raising back to the ceiling is allowed" }
    keys.updateOwnLimits(anna, 10, 100L)
    keys.configure(master, Channel.NATIVE, anna.clientId, settings().copy(maximumTokens = 300, dailyTokenLimit = 500L))
    keys.updateOwnLimits(anna, 300, 500L)
    keys.configure(master, Channel.NATIVE, anna.clientId, settings().copy(maximumTokens = 10, dailyTokenLimit = 100L))
    check(keys.ownLimits(anna) == Triple(10, 100L, 45L)) { "own limits readable with today's usage: ${keys.ownLimits(anna)}" }
    check(runCatching { keys.updateOwnLimits(anna, 11, 100L) }.isFailure) { "the master lowering the limits lowers the ceiling" }
    check(keys.ownLimits(anna) == Triple(10, 100L, 45L)) { "own limits readable with today's usage: ${keys.ownLimits(anna)}" }
    // Re-sending unchanged limits (an expiry or priority edit) must not turn a client's self-lowered limit into its ceiling.
    keys.configure(master, Channel.NATIVE, anna.clientId, ClientSettings(maximumTokens = 300, dailyTokenLimit = 500L))
    keys.updateOwnLimits(anna, 50, 200L)
    keys.configure(master, Channel.NATIVE, anna.clientId, settings().copy(expiresAt = 0, priority = settings().priority, maximumTokens = 50, dailyTokenLimit = 200L))
    keys.updateOwnLimits(anna, 300, 500L)
    check(settings().maximumTokens == 300 && settings().dailyTokenLimit == 500L) { "unrelated master edit kept the ceiling: ${settings()}" }
    keys.updateOwnLimits(anna, 50, 200L)
    keys.configure(master, Channel.NATIVE, anna.clientId, ClientSettings(maximumTokens = 80, dailyTokenLimit = 200L))
    check(runCatching { keys.updateOwnLimits(anna, 81, 200L) }.isFailure) { "a changed limit is the new ceiling" }
    keys.updateOwnLimits(anna, 80, 500L)  // the unchanged daily limit kept its ceiling
    keys.updateOwnLimits(anna, 80, 200L)
    check(runCatching { keys.updateOwnLimits(anna, 0, 1000L) }.isFailure) { "invalid own limits refused" }
    check(runCatching { keys.updateOwnLimits(master, 10, 1000L) }.isFailure) { "master has no client limits to set" }
    println("Daily budget checks passed: midnight settlement, same-day settlement, refused requests are not counted")
}
