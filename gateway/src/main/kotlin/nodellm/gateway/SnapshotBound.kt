package nodellm.gateway

import com.google.gson.Gson
import nodellm.core.ChatMessage

/**
 * Keeps a persisted conversation snapshot under the store's size cap, so a long Work run never dies of a persistence error and its
 * terminal result is always written. Only the saved copy is bounded; the live run keeps its whole transcript. Like the prompt's
 * rolling window, the newest messages are kept and the oldest are replaced by one marker that counts the dropped ones. If the
 * snapshot is still too large (very long reasoning or events), those parts are dropped as well, in that order.
 */
internal object SnapshotBound {
    const val CAP_BYTES = 524_288
    private const val MARGIN = 4_096
    private val gson = Gson()
    private fun size(value: Any?) = gson.toJson(value).toByteArray().size

    @Suppress("UNCHECKED_CAST")
    fun bound(view: Map<String, Any?>): Map<String, Any?> {
        if (size(view) <= CAP_BYTES - MARGIN) return view
        val transcript = view["transcript"] as? List<ChatMessage> ?: emptyList()
        var rest = view + ("transcript" to emptyList<ChatMessage>())
        for (drop in listOf(emptySet(), setOf("reasoning"), setOf("reasoning", "events"))) {
            rest = rest + drop.associateWith { emptyList<Any>() }
            val room = CAP_BYTES - MARGIN - size(rest)
            if (room > 0) return rest + ("transcript" to newest(transcript, room))
        }
        return rest
    }

    /** The newest messages that fit in [room] bytes, after a marker for the dropped ones; an orphan tool result is not kept first. */
    private fun newest(transcript: List<ChatMessage>, room: Int): List<ChatMessage> {
        var used = 0
        var start = transcript.size
        while (start > 0) {
            val cost = size(transcript[start - 1]) + 1
            if (used + cost > room) break
            used += cost; start--
        }
        while (start < transcript.size && transcript[start].role == "tool") start++
        if (start == 0) return transcript
        val marker = ChatMessage("user", "[$start earlier messages of this run are not kept in the saved copy.]")
        return if (size(marker) + used <= room) listOf(marker) + transcript.subList(start, transcript.size) else transcript.subList(start, transcript.size)
    }
}
