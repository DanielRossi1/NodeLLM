package nodellm.gateway

/**
 * Read-aloud for the master's page inside the app (the speech port): the page sends one text per sentence, and they are spoken in
 * order with the same [Speaker] as hands-free (the app's voice model first, the platform engine only when there is no app voice).
 * A [Speaker] speaks one text at a time and a new text replaces the running one, so the texts are queued here and the next ones
 * start when the previous one is done: everything queued by then (same language, up to [MAXIMUM_BATCH_CHARS]) is spoken as one text, which keeps the
 * voice's look-ahead running across sentences. With [coalesceMillis] above 0 the first text waits that long for the rest of a burst. [finished] reports every accepted text exactly once, with null when it was spoken or a
 * reason when it was not; after a problem the rest of the queue ends with the same reason. [cancel] drops everything and reports nothing.
 */
class PageSpeech(private val speaker: Speaker, private val coalesceMillis: Long = 0L, private val finished: (id: Long, problem: String?) -> Unit) {
    private class Item(val id: Long, val text: String, val language: String?)
    /** Queued texts of one language spoken as one text, so the voice chunks and prefetches across the sentence ends instead of draining its audio after each sentence. */
    private class Batch(val ids: List<Long>, val text: String, val language: String?)

    private val lock = Any()
    private val queue = ArrayDeque<Item>()
    private var running = false
    private var epoch = 0L
    private var waiting = false
    private val timer by lazy { java.util.concurrent.Executors.newSingleThreadScheduledExecutor { task -> Thread(task, "nodellm-page-speech").apply { isDaemon = true } } }

    /** The outcome of [speak]: [problem] is set when nothing was queued, and tells the page why. */
    class Accepted(val ok: Boolean, val problem: String?)

    fun speak(id: Long, text: String, language: String?): Accepted {
        speaker.unavailableReason?.let { return Accepted(false, it) }
        val start = synchronized(lock) {
            queue.addLast(Item(id, text, language))
            // The page sends the sentences of one reply in a burst: waiting a moment lets them reach the voice as one text, so its first chunk is a sensible size
            // and no sentence waits for the previous one's audio to drain.
            if (coalesceMillis > 0 && !running) {
                if (!waiting) { waiting = true; val mine = epoch; timer.schedule({ release(mine) }, coalesceMillis, java.util.concurrent.TimeUnit.MILLISECONDS) }
                null
            } else next()
        }
        start?.let(::begin)
        return Accepted(true, null)
    }

    fun cancel() {
        synchronized(lock) { epoch++; queue.clear(); running = false; waiting = false }
        speaker.stop()
    }

    private fun release(mine: Long) {
        val start = synchronized(lock) { if (mine != epoch) return; waiting = false; next() }
        start?.let(::begin)
    }

    private fun next(): Pair<Batch, Long>? {
        if (running) return null
        val first = queue.removeFirstOrNull() ?: return null
        val members = arrayListOf(first)
        var chars = first.text.length
        while (queue.isNotEmpty() && queue.first().language == first.language && chars + 1 + queue.first().text.length <= MAXIMUM_BATCH_CHARS) {
            members += queue.removeFirst().also { chars += 1 + it.text.length }
        }
        running = true
        return Batch(members.map { it.id }, members.joinToString(" ") { it.text }, first.language) to epoch
    }

    private fun begin(start: Pair<Batch, Long>) {
        val (item, mine) = start
        val accepted = try { speaker.speak(item.text, item.language) { problem -> ended(item, mine, problem) } } catch (_: Exception) { false }
        if (!accepted) ended(item, mine, speaker.unavailableReason ?: Speaker.NO_VOICE)
    }

    private fun ended(item: Batch, mine: Long, problem: String?) {
        val (follow, rest) = synchronized(lock) {
            if (mine != epoch) return
            running = false
            if (problem != null) { val dropped = queue.toList(); queue.clear(); null to dropped } else next() to emptyList()
        }
        item.ids.forEach { finished(it, problem) }
        rest.forEach { finished(it.id, problem) }
        follow?.let(::begin)
    }

    private companion object {
        /** The speech port's text limit is per sentence; a batch stays within what one synthesis answer may hold (TtsLimits.MAX_CHARS per chunk, chunks are small). */
        const val MAXIMUM_BATCH_CHARS = 3000
    }
}
