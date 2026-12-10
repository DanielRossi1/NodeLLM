package nodellm.core

/** Per-day key usage: bounded window, late settlement, persistence and legacy records. */
fun main() {
    var history = UsageHistory.add(null, 100, requests = 1)
    history = UsageHistory.add(history, 100, prompt = 7, completion = 3)
    check(history == listOf(DayUsage(100, 1, 7, 3)))
    history = UsageHistory.add(history, 101, requests = 2)
    history = UsageHistory.add(history, 100, completion = 5) // lease reserved yesterday, settled after midnight
    check(history == listOf(DayUsage(100, 1, 7, 8), DayUsage(101, 2, 0, 0))) { history.toString() }
    for (day in 102L..140L) history = UsageHistory.add(history, day, requests = 1)
    check(history.size == UsageHistory.DAYS && history.first().day == 110L && history.last().day == 140L)
    check(UsageHistory.add(history, 105, completion = 1) == history) { "Days outside the window are ignored" }

    val master = Identity("master", "native", Role.MASTER, emptySet())
    var saved = emptyList<KeyRecord>()
    val keys = KeyRegistry(persist = { saved = it })
    val issued = keys.issue(master, Channel.NATIVE, "anna", Scopes.user)
    val anna = keys.authenticate(issued.secret)!!
    keys.reserve(anna, 10).finish(GenerationOutcome(FinishReason.STOP, 4, 6))
    keys.reserve(anna, 10).finish(GenerationOutcome(FinishReason.STOP, 2, 1))
    keys.flush()   // usage counters are written coalesced; shutdown flushes them
    val today = System.currentTimeMillis() / 86_400_000
    val daily = KeyRegistry(saved).details(master, Channel.NATIVE).single().second.daily
    check(daily == listOf(DayUsage(today, 2, 6, 7))) { daily.toString() }
    keys.configure(master, Channel.NATIVE, issued.id, ClientSettings(maximumTokens = 8))
    check(keys.details(master, Channel.NATIVE).single().second.daily == daily) { "Editing limits keeps the history" }
    check(runCatching { ClientSettings(daily = List(32) { DayUsage(it.toLong()) }).validate() }.isFailure)
    check(KeyRegistry(listOf(saved.single().copy(settings = saved.single().settings!!.copy(daily = null)))).details(master, Channel.NATIVE).single().second.daily == null)
    println("Usage history checks passed: per-day counters, late settlement, 31-day window, persistence, edits, legacy records")
}
