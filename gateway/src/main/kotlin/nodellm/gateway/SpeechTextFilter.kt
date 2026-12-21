package nodellm.gateway

/** One whisper segment as the native engine reports it: raw text and whisper's no-speech probability (0..1). */
data class SpeechSegment(val text: String, val noSpeechProbability: Float)

/**
 * Post-decoding clean-up of whisper output (pure, host-checked). Two rules, both documented in docs/speech.md:
 * 1. Known hallucinations: whisper emits a few stock phrases (subtitle credits, "thank you for watching") on silence or
 *    noise. A phrase is dropped when it is the whole utterance, or when its segment has a no-speech probability at or above
 *    [NO_SPEECH_DROP] (whisper's own skip threshold). A phrase inside a segment the model believes is speech is kept.
 * 2. Repetition loops: a word sequence of up to [MAX_NGRAM] words repeated more than [MAX_REPEATS] times in a row is cut
 *    to [MAX_REPEATS] copies.
 */
object SpeechTextFilter {
    /** Whisper's default no_speech_thold; above it whisper itself treats the segment as silence. */
    const val NO_SPEECH_DROP = 0.6f
    const val MAX_REPEATS = 3
    const val MAX_NGRAM = 8

    /** Normalized (lowercase, letters and digits only, single spaces) stock phrases. Keep the list short and documented. */
    val HALLUCINATIONS: Set<String> = setOf(
        "sottotitoli creati dalla comunità amara org",
        "sottotitoli a cura di qtss",
        "grazie per la visione",
        "subtitles by the amara org community",
        "thank you for watching",
        "thanks for watching",
    )

    fun normalize(text: String): String = text.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    /** Final text of one utterance: hallucinated segments removed, then repetition loops collapsed. Empty when nothing is left. */
    fun clean(segments: List<SpeechSegment>): String {
        val whole = normalize(segments.joinToString(" ") { it.text })
        val kept = segments.filterNot { segment ->
            val phrase = normalize(segment.text)
            phrase in HALLUCINATIONS && (whole == phrase || segment.noSpeechProbability >= NO_SPEECH_DROP)
        }
        return collapseRepeats(kept.joinToString("") { it.text }.trim())
    }

    /**
     * Collapses runs of a repeated word sequence (1 to [MAX_NGRAM] words) longer than [MAX_REPEATS] to [MAX_REPEATS]. Only dropped
     * words are removed: the whitespace around the kept words (spaces, line breaks) stays as the engine wrote it.
     */
    fun collapseRepeats(text: String): String {
        val words = Regex("\\S+").findAll(text).toList()
        val keys = words.map { normalize(it.value) }
        val keep = BooleanArray(words.size)
        var i = 0
        while (i < words.size) {
            val run = longestRun(keys, i)
            if (run == null) { keep[i] = true; i++; continue }
            val (length, copies) = run
            for (c in 0 until minOf(copies, MAX_REPEATS)) for (k in 0 until length) keep[i + c * length + k] = true
            i += length * copies
        }
        val out = StringBuilder(text.length)
        words.forEachIndexed { index, word ->
            if (!keep[index]) return@forEachIndexed
            if (out.isNotEmpty()) out.append(text, words[index - 1].range.last + 1, word.range.first)
            out.append(word.value)
        }
        return out.toString()
    }

    /** The shortest n-gram starting at [start] repeated more than [MAX_REPEATS] times, as (length, copies); null when none. */
    private fun longestRun(keys: List<String>, start: Int): Pair<Int, Int>? {
        for (length in 1..MAX_NGRAM) {
            if (start + length > keys.size) break
            val gram = keys.subList(start, start + length)
            if (gram.any { it.isEmpty() }) continue
            var copies = 1
            while (start + (copies + 1) * length <= keys.size &&
                keys.subList(start + copies * length, start + (copies + 1) * length) == gram) copies++
            if (copies > MAX_REPEATS) return length to copies
        }
        return null
    }
}
