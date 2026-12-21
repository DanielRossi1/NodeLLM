package nodellm.gateway

/**
 * The one chunk policy of every synthesis path (hands-free, chat read-aloud, long `/v1/audio/speech` texts): a chunk is a whole sentence, so the
 * voice keeps its intonation to the full stop. Very short sentences are merged with their neighbour ([MINIMUM_CHARS]); only a sentence longer than
 * [LONG_CHARS] is split, and only at a comma, semicolon, colon or dash. The first sentence is what the listener waits for, so when it is longer than
 * [FIRST_LONG_CHARS] it is cut at the first clause end after [FIRST_SPLIT_FROM] characters: the first audio comes sooner, and never from the middle of a phrase.
 * Pure: the streaming splitter ([SpokenSentenceStream]) emits sentences that this policy then plans.
 */
object SpeechChunks {
    /** A sentence shorter than this is spoken together with its neighbour: a very short synthesis call has poor prosody and pays the engine's fixed cost alone. */
    const val MINIMUM_CHARS = 20
    /** A sentence longer than this is split at clause ends. */
    const val LONG_CHARS = 200
    /** The first sentence is split sooner (the listener waits for its audio). */
    const val FIRST_LONG_CHARS = 150
    /** The first cut of a long first sentence is the first clause end at or after this many characters. */
    const val FIRST_SPLIT_FROM = 60
    /** A clause still longer than this is cut at a space (no punctuation to use). */
    const val HARD_CHARS = 300

    private val clauseEnd = Regex("(?<=[,;:—–])\\s+")

    /** Chunks for [sentences]; [first] says the list starts the answer (its first sentence uses the shorter first limit). */
    fun plan(sentences: List<String>, first: Boolean = true): List<String> {
        val pieces = sentences.flatMapIndexed { index, sentence -> split(sentence.trim(), first && index == 0) }.filter { it.isNotEmpty() }
        val out = ArrayList<String>()
        var carry = ""
        for (piece in pieces) {
            val text = if (carry.isEmpty()) piece else "$carry $piece"
            if (text.length < MINIMUM_CHARS) carry = text else { out += text; carry = "" }
        }
        if (carry.isNotEmpty()) { if (out.isEmpty()) out += carry else out[out.lastIndex] = out.last() + " " + carry }
        return out
    }

    /** One sentence as itself when it is not long, else its clauses grouped up to [LONG_CHARS] (the start of the answer: cut early). */
    fun split(sentence: String, startOfAnswer: Boolean = false): List<String> {
        if (sentence.length <= if (startOfAnswer) FIRST_LONG_CHARS else LONG_CHARS) return listOf(sentence)
        val clauses = sentence.split(clauseEnd).flatMap { spaceSplit(it) }
        val out = ArrayList<String>()
        var current = StringBuilder()
        var openingCut = startOfAnswer
        for (clause in clauses) {
            if (current.isNotEmpty() && (openingCut && current.length >= FIRST_SPLIT_FROM || current.length + 1 + clause.length > LONG_CHARS)) {
                out += current.toString(); current = StringBuilder(); openingCut = false
            }
            if (current.isNotEmpty()) current.append(' ')
            current.append(clause)
        }
        if (current.isNotEmpty()) out += current.toString()
        return out
    }

    private fun spaceSplit(text: String): List<String> {
        val out = ArrayList<String>()
        var rest = text.trim()
        while (rest.length > HARD_CHARS) {
            val at = rest.lastIndexOf(' ', HARD_CHARS).takeIf { it > 0 } ?: HARD_CHARS
            out += rest.substring(0, at).trim(); rest = rest.substring(at).trim()
        }
        if (rest.isNotEmpty()) out += rest
        return out
    }
}
