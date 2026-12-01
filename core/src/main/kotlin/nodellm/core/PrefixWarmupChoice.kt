package nodellm.core

/** Where the signature a warm-up replays came from. */
enum class PrefixWarmupSource { SAVED, SYNTHESIZED }

object PrefixWarmupChoice {
    /**
     * The saved plain chat signature is replayed only while its system inputs equal the master's current chat settings. A
     * stale one (changed instructions, effort, skills or tools since its turn) would prefill text that no chat turn renders.
     * A saved Work signature is never replayed for chat: only the chat kind qualifies.
     */
    fun choose(saved: PrefixSignature?, current: PrefixSignature): Pair<PrefixSignature, PrefixWarmupSource> {
        val usable = saved != null && PrefixSignature.kindOf(saved.tools) == PrefixSignature.CHAT &&
            saved.copy(promptTokens = 0, prefillMillis = 0) == current.copy(promptTokens = 0, prefillMillis = 0)
        return if (usable) saved!! to PrefixWarmupSource.SAVED else current to PrefixWarmupSource.SYNTHESIZED
    }

    /**
     * The newest saved Work signature of the same master (owner and personal instructions) that a warm-up may replay after
     * the chat one; [saved] is newest first. Its skill text, including the project tree, may differ from the current run:
     * the replay then reuses only the common prefix, which costs prefill time and no correctness.
     */
    fun chooseWork(saved: List<PrefixSignature>, current: PrefixSignature): PrefixSignature? = saved.firstOrNull {
        PrefixSignature.kindOf(it.tools) != PrefixSignature.CHAT && it.owner == current.owner && it.personalInstructions == current.personalInstructions
    }

    /** Log line of a Work warm-up that has no saved signature to replay; [saved] is the number of saved Work signatures. */
    fun workSkipLine(saved: Int): String = "Prefix warm-up kind=work skipped: no matching signature (saved=$saved)"
}
