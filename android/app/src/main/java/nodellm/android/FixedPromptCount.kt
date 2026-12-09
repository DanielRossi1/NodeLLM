package nodellm.android

/** Tokens of the repeated part of the master chat prompt; [exact] when the loaded model's own tokenizer and chat template counted it. */
internal data class FixedPromptCount(val tokens: Int, val exact: Boolean)

/** One count per model and prompt content: the key changes with the instructions, skills or tool set, so a stale count is never reused. */
internal object FixedPromptCache {
    private val counts = object : LinkedHashMap<String, Int>(8, 0.75f, true) { override fun removeEldestEntry(eldest: Map.Entry<String, Int>) = size > 8 }
    @Synchronized fun get(key: String): Int? = counts[key]
    @Synchronized fun put(key: String, tokens: Int) { counts[key] = tokens }
    private val retryAt = HashMap<String, Long>()
    /** After a failed or timed-out count the next try waits, so the 3-second refresh of the Models page cannot stack blocked requests. */
    @Synchronized fun mayCount(key: String, now: Long = System.currentTimeMillis()) = (retryAt[key] ?: 0L) <= now
    @Synchronized fun failed(key: String, now: Long = System.currentTimeMillis()) { if (retryAt.size > 16) retryAt.clear(); retryAt[key] = now + 30_000L }
}
