package nodellm.core

/** Regression: a force-stop or update during a model load must not be reported as a memory kill, and loops stop. */
fun main() {
    // Platform codes map to the causes; signal kills count as memory only from a background importance.
    val service = 300; val foreground = 100
    check(ExitReason.fromPlatform(3, foreground) == ExitReason.LOW_MEMORY) { "low memory reason" }
    check(ExitReason.fromPlatform(2, service) == ExitReason.LOW_MEMORY && ExitReason.fromPlatform(2, 400) == ExitReason.LOW_MEMORY) { "background signal" }
    check(ExitReason.fromPlatform(2, foreground) == ExitReason.OTHER) { "foreground signal is not memory" }
    check(ExitReason.fromPlatform(4, foreground) == ExitReason.CRASH && ExitReason.fromPlatform(5, service) == ExitReason.CRASH) { "crash reasons" }
    check(ExitReason.fromPlatform(10, foreground) == ExitReason.USER_STOPPED && ExitReason.fromPlatform(11, foreground) == ExitReason.USER_STOPPED) { "user reasons" }
    check(ExitReason.fromPlatform(16, foreground) == ExitReason.PACKAGE_UPDATED) { "update reason" }
    check(ExitReason.fromPlatform(1, foreground) == ExitReason.EXIT_SELF) { "self exit reason" }
    for (other in listOf(0, 6, 7, 8, 9, 12, 13, 14, 15, 99)) {
        check(ExitReason.fromPlatform(other, service) == ExitReason.OTHER) { "reason $other must not be memory or crash" }
    }

    val load = InterruptedLoad("model-a.gguf", 1_000L)
    fun exit(at: Long, reason: ExitReason) = ProcessExit(at, reason)
    // Only the exit at or after the load start belongs to it; an older memory kill is ignored.
    val exits = listOf(exit(2_000L, ExitReason.USER_STOPPED), exit(500L, ExitReason.LOW_MEMORY), exit(1_200L, ExitReason.CRASH))
    check(LoadRecovery.exitFor(load, exits) == exit(1_200L, ExitReason.CRASH)) { "earliest exit after the start is the cause" }
    check(LoadRecovery.exitFor(load, listOf(exit(500L, ExitReason.LOW_MEMORY))) == null) { "exits before the start are not this load" }
    // Records from an older build carry no start time: the newest exit is taken.
    check(LoadRecovery.exitFor(InterruptedLoad("model-a.gguf", null), exits) == exit(2_000L, ExitReason.USER_STOPPED)) { "legacy newest" }

    val first = 0
    check(LoadRecovery.decide(load, listOf(exit(1_500L, ExitReason.LOW_MEMORY)), first) == LoadRecoveryVerdict.OUT_OF_MEMORY) { "memory kill" }
    check(LoadRecovery.decide(load, listOf(exit(1_500L, ExitReason.LOW_MEMORY)), 5) == LoadRecoveryVerdict.OUT_OF_MEMORY) { "memory wins over the loop guard" }
    check(LoadRecovery.decide(load, listOf(exit(1_500L, ExitReason.CRASH)), first) == LoadRecoveryVerdict.CRASHED) { "crash skips" }
    check(LoadRecovery.decide(load, listOf(exit(1_500L, ExitReason.USER_STOPPED)), first) == LoadRecoveryVerdict.AUTO_LOAD) { "force-stop retries" }
    check(LoadRecovery.decide(load, listOf(exit(1_500L, ExitReason.PACKAGE_UPDATED)), first) == LoadRecoveryVerdict.AUTO_LOAD) { "update retries" }
    check(LoadRecovery.decide(load, listOf(exit(1_500L, ExitReason.OTHER)), first) == LoadRecoveryVerdict.AUTO_LOAD) { "other retries" }
    check(LoadRecovery.decide(load, emptyList(), first) == LoadRecoveryVerdict.AUTO_LOAD) { "no matching record retries" }
    check(LoadRecovery.decide(load, listOf(exit(1_500L, ExitReason.USER_STOPPED)), 1) == LoadRecoveryVerdict.REPEATED) { "second interruption stops the loop" }
    check(LoadRecovery.decide(load, null, first) == LoadRecoveryVerdict.INTERRUPTED) { "before API 30 the cause is unknown" }
    check(LoadRecovery.decide(load, null, 3) == LoadRecoveryVerdict.INTERRUPTED) { "unknown cause stays skipped" }

    check(LoadRecoveryVerdict.AUTO_LOAD.notice == null && !LoadRecoveryVerdict.AUTO_LOAD.skipsLoad) { "auto-load has no notice" }
    check(LoadRecoveryVerdict.OUT_OF_MEMORY.notice!!.contains("(out of memory)")) { "memory notice keeps its wording" }
    check(LoadRecoveryVerdict.INTERRUPTED.notice!!.contains("was interrupted") && !LoadRecoveryVerdict.INTERRUPTED.notice!!.contains("memory")) { "neutral notice" }
    check(LoadRecoveryVerdict.values().filter { it.skipsLoad }.size == 4) { "every verdict except auto-load skips" }
    println("Load recovery checks passed: platform reasons, exit timestamps, memory and crash verdicts, loop guard and API below 30")
}
