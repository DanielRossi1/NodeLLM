package nodellm.core

/** Regression: a Work run paid its full prefix at step 1. The master's newest Work signature may warm up, never a chat one. */
fun main() {
    val code = ModelTool("code.run", "Run code.", "code", "Code.")
    val chatTools = listOf(ModelTool("skills.read", "Read a skill.", "name", "Skill."))
    val current = PrefixSignature.of(GenerationParameters(cacheOwner = "master", personalInstructions = "Be brief."), 0)
    val work = PrefixSignature.of(GenerationParameters(cacheOwner = "master", personalInstructions = "Be brief.", tools = chatTools + code,
        skillContext = "Project tree A"), 3500, PrefixRate(1024, 60_000))
    val otherProject = work.copy(skillContext = "Project tree B")
    val otherMaster = work.copy(owner = "client")
    val otherInstructions = work.copy(personalInstructions = "Old")
    val chatOnly = PrefixSignature.of(GenerationParameters(cacheOwner = "master", tools = chatTools), 3100, PrefixRate(1024, 50_000))

    check(PrefixWarmupChoice.chooseWork(listOf(work), current) == work) { "the saved Work signature of the same master is replayed" }
    check(PrefixWarmupChoice.chooseWork(listOf(chatOnly, work), current) == work) { "a chat signature in the list is skipped" }
    check(PrefixWarmupChoice.chooseWork(listOf(otherProject, work), current) == otherProject) { "the newest matching Work signature wins" }
    check(PrefixWarmupChoice.chooseWork(listOf(otherMaster), current) == null) { "a client's Work signature is never replayed for the master" }
    check(PrefixWarmupChoice.chooseWork(listOf(otherInstructions), current) == null) { "changed personal instructions make the Work signature stale" }
    check(PrefixWarmupChoice.chooseWork(listOf(chatOnly), current) == null) { "chat-only signatures give no Work warm-up" }
    check(PrefixWarmupChoice.chooseWork(emptyList(), current) == null) { "no saved Work signature, no Work warm-up" }
    // The chat choice is unchanged: a Work signature is still never replayed for chat.
    check(PrefixWarmupChoice.choose(work, current).second == PrefixWarmupSource.SYNTHESIZED) { "chat choice ignores Work signatures" }
    // a skipped Work warm-up says why, with the number of saved Work signatures it looked at.
    check(PrefixWarmupChoice.workSkipLine(0) == "Prefix warm-up kind=work skipped: no matching signature (saved=0)") { "empty list is logged" }
    check(PrefixWarmupChoice.workSkipLine(2).endsWith("(saved=2)")) { "the count of saved signatures is logged" }
    // A stopped warm-up is reported as a normal stop with its saved size, never as an error.
    val timeLimit = PrefixWarmupPolicy.stoppedLine("time-limit", 2869)
    check(timeLimit.startsWith("stopped at its time limit") && timeLimit.contains("with 2869 prefix tokens saved") && timeLimit.contains("not an error")) { "time limit: $timeLimit" }
    check(!PrefixWarmupPolicy.stoppedLine(null, 10).contains("failed") && PrefixWarmupPolicy.stoppedLine("model-changed", 10).contains("not an error")) { "other stops" }
    println("Work warm-up choice checks passed: newest same-master Work signature, chat and other owners excluded")
}
