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
    keys.updateOwnLimits(anna, 10, 1000L)
    check(settings().maximumTokens == 10 && settings().dailyTokenLimit == 1000L) { "own limits apply: ${settings()}" }
    check(keys.ownLimits(anna) == Triple(10, 1000L, 45L)) { "own limits readable with today's usage: ${keys.ownLimits(anna)}" }
    check(runCatching { keys.updateOwnLimits(anna, 0, 1000L) }.isFailure) { "invalid own limits refused" }
    check(runCatching { keys.updateOwnLimits(master, 10, 1000L) }.isFailure) { "master has no client limits to set" }
    println("Daily budget checks passed: midnight settlement, same-day settlement, refused requests are not counted")
}
