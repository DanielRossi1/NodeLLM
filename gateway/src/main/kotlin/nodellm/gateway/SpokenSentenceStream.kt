package nodellm.gateway

/**
 * Cuts the VISIBLE text of an answer that is still being written into sentences a voice can start reading at once (docs/speech.md,
 * "Speaking while the model writes"). Input is the cumulative visible markdown so far (the caller removes reasoning and tool-call markup first,
 * see [ConversationEngine.visibleSoFar]); output is cleaned sentences ([SpokenText]) that are final: text already cut is never revised.
 *
 * A sentence ends at `. ! ? …` (with closing quotes or brackets) followed by whitespace, or at a paragraph break; never inside a number
 * (`3.14`, `1.000`: no whitespace follows), after an abbreviation (`ecc.`, `es.`, `Sig.`, `Dr.`, `e.g.`), after an initial or a single letter,
 * after a list marker (`1.`), and never inside a fenced code block (a closed block becomes SpokenText's "code omitted" sentence, an unclosed one
 * waits). A list item, heading or table row ends at its line break. A sentence shorter than [MINIMUM_CHARS] waits and is spoken with the next one.
 * A very long run without a full stop is cut at the first comma, semicolon or colon after [SpeechChunks.LONG_CHARS] characters, or at a space
 * after [SpeechChunks.HARD_CHARS]. [finish] flushes the rest. Pure and single-threaded: one instance per answer.
 */
class SpokenSentenceStream(private val language: String? = null, private val minimumChars: Int = SpeechChunks.MINIMUM_CHARS) {
    private var text = ""
    /** Characters of [text] already cut into sentences: a stable prefix (a later snapshot must start with it). */
    private var consumed = 0
    private var carry = ""
    private var finished = false
    /** True when a later snapshot no longer started with the text already cut (the model rewrote it): nothing more is cut from it. */
    var diverged = false; private set
    /** Sentences returned so far. */
    var emitted = 0; private set

    /** Adds the newest cumulative visible text; returns the sentences that became complete. */
    fun update(visible: String): List<String> {
        if (finished || diverged) return emptyList()
        if (!accept(visible)) return emptyList()
        return scan(final = false)
    }

    /** The answer is complete: [finalVisible] (when given) replaces the last snapshot; everything left is returned. */
    fun finish(finalVisible: String? = null): List<String> {
        if (finished) return emptyList()
        if (!diverged && finalVisible != null) accept(finalVisible)
        finished = true
        if (diverged) return emptyList()
        return scan(final = true)
    }

    /**
     * A snapshot shorter than what is already cut is transient (a half-written marker was cut away, the caller has no text between two turns): it is ignored,
     * never a rewrite. Only a snapshot at least as long that no longer starts with the cut text is a rewrite ([diverged]).
     */
    private fun accept(visible: String): Boolean {
        if (visible.length < consumed) return false
        if (visible.regionMatches(0, text, 0, consumed)) { text = visible; return true }
        if (consumed == 0) { text = visible; return true }
        diverged = true
        return false
    }

    private fun scan(final: Boolean): List<String> {
        val out = ArrayList<String>()
        val n = text.length
        var start = consumed
        var i = start
        fun cut(end: Int, next: Int = end) { emit(text.substring(start, end), out); start = next; i = next }
        while (i < n) {
            if (lineStart(i)) {
                val fence = fenceAt(i)
                if (fence != null) {
                    if (i > start) emit(text.substring(start, i), out)
                    start = i
                    val close = closeOf(fence, i, final)
                    if (close < 0) { if (final) start = n; break } // an unclosed block waits (and is dropped at the end: code is never read)
                    emit(text.substring(i, close), out); start = close; i = close
                    continue
                }
            }
            val c = text[i]
            when {
                c in TERMINATORS -> {
                    var last = i
                    while (last + 1 < n && text[last + 1] in TERMINATORS) last++
                    var after = last + 1
                    while (after < n && text[after] in CLOSERS) after++
                    if (after >= n && !final) break // the next character decides: more digits or a space
                    if (after >= n || text[after].isWhitespace()) {
                        val kind = if (c == '.' && last == i) abbreviationBefore(start, i) else Abbreviation.NONE
                        when (kind) {
                            Abbreviation.ALWAYS -> i = after
                            Abbreviation.NONE -> cut(after)
                            Abbreviation.BEFORE_NUMBER -> {
                                var next = after
                                while (next < n && text[next].isWhitespace()) next++
                                if (next >= n && !final) break // what follows decides: a digit continues the reference, anything else ends the sentence
                                if (next < n && text[next].isDigit()) i = after else cut(after)
                            }
                        }
                    } else i = after
                }
                c == '\n' -> {
                    if (i + 1 >= n && !final) break
                    if (breaksBlock(start, i)) cut(i, i + 1) else i++
                }
                (c == ',' || c == ';' || c == ':') && i - start >= SpeechChunks.LONG_CHARS -> {
                    if (i + 1 >= n && !final) break
                    if (i + 1 >= n || text[i + 1].isWhitespace()) cut(i + 1) else i++
                }
                c == ' ' && i - start >= SpeechChunks.HARD_CHARS -> cut(i)
                else -> i++
            }
        }
        if (final) { if (start < n) emit(text.substring(start), out); if (carry.isNotEmpty()) { out += carry; carry = "" }; consumed = n }
        else consumed = start
        emitted += out.size
        return out
    }

    /** Cleans one raw segment and either returns it, or holds it back when it is too short to read on its own. */
    private fun emit(raw: String, out: MutableList<String>) {
        val cleaned = SpokenText.sentences(raw, language).joinToString(" ")
        if (cleaned.isBlank()) return
        val sentence = if (carry.isEmpty()) cleaned else "$carry $cleaned"
        if (sentence.length < minimumChars) carry = sentence else { out += sentence; carry = "" }
    }

    private fun lineStart(i: Int) = i == 0 || text[i - 1] == '\n'

    /** A code fence opening at [i] (up to three spaces of indent, then three or more backticks or tildes): its marker, else null. */
    private fun fenceAt(i: Int): String? {
        var j = i
        while (j < text.length && j - i < 3 && text[j] == ' ') j++
        if (j >= text.length || (text[j] != '`' && text[j] != '~')) return null
        val mark = text[j]
        var k = j
        while (k < text.length && text[k] == mark) k++
        return if (k - j >= 3) text.substring(j, k) else null
    }

    /** End of the line that closes the fence opened at [open] (index of its line break or the end), or -1 while it is still open. */
    private fun closeOf(marker: String, open: Int, final: Boolean): Int {
        var line = text.indexOf('\n', open).let { if (it < 0) return -1 else it + 1 }
        while (line < text.length) {
            val end = text.indexOf('\n', line).let { if (it < 0) text.length else it }
            val body = text.substring(line, end).trim()
            val closes = body.length >= marker.length && body.all { it == marker[0] }
            // A line that is only a fence closes it, but only once its end is known (the line break arrived, or the answer is final), so a longer run is not cut in two.
            if (closes && (end < text.length || final)) return end
            line = end + 1
        }
        return -1
    }

    /** A line break ends the sentence when a blank line follows, the line itself is a list item, heading, quote or table row, or the next line starts one. */
    private fun breaksBlock(start: Int, newline: Int): Boolean {
        val lineBegin = maxOf(start, text.lastIndexOf('\n', newline - 1) + 1)
        if (BLOCK_LINE.containsMatchIn(text.substring(lineBegin, newline).let { if (it.length > 8) it.substring(0, 8) else it })) return true
        var j = newline + 1
        while (j < text.length && (text[j] == ' ' || text[j] == '\t')) j++
        if (j >= text.length) return false
        if (text[j] == '\n') return true
        val head = text.substring(j, minOf(text.length, j + 8))
        return BLOCK_LINE.containsMatchIn(head) || fenceAt(j) != null
    }

    /** How the period at [dot] ends its token: an abbreviation, an initial, a single letter or a list number never ends a sentence; see [Abbreviation]. */
    private fun abbreviationBefore(start: Int, dot: Int): Abbreviation {
        var tokenStart = dot
        while (tokenStart > start && !text[tokenStart - 1].isWhitespace()) tokenStart--
        val token = text.substring(tokenStart, dot).trimStart('"', '\'', '(', '[', '«', '“', '*', '_')
        if (token.isEmpty()) return Abbreviation.NONE
        if (token.length == 1 && token[0].isLetter()) return Abbreviation.ALWAYS
        if (token.all { it.isDigit() }) return if (text.substring(maxOf(start, text.lastIndexOf('\n', dot) + 1), tokenStart).isBlank()) Abbreviation.ALWAYS else Abbreviation.NONE // "1." opens a list item
        val lower = token.lowercase()
        if (lower in ABBREVIATIONS) return Abbreviation.ALWAYS
        if (lower in NUMBERED_ABBREVIATIONS) return Abbreviation.BEFORE_NUMBER
        // "e.g", "U.S", "s.r.l": every dotted part is one letter. "example.com" or "main.kt" are words that end a sentence.
        if ('.' in lower && lower.split('.').all { it.length <= 1 }) return Abbreviation.ALWAYS
        return Abbreviation.NONE
    }

    /** What a token before a period is: [ALWAYS] an abbreviation, [BEFORE_NUMBER] one only when a number follows ("art. 5", "No. 3"), [NONE] a word that ends the sentence. */
    private enum class Abbreviation { NONE, ALWAYS, BEFORE_NUMBER }

    companion object {
        private val TERMINATORS = setOf('.', '!', '?', '…', '。', '！', '？')
        private val CLOSERS = setOf('"', '\'', '”', '’', '»', ')', ']', '」', '』', '*', '_')
        private val BLOCK_LINE = Regex("^\\s{0,3}(?:[-*+]\\s|\\d{1,3}[.)]\\s|#{1,6}\\s|>|\\|)")
        /**
         * Lower case, without the final dot. Italian and English abbreviations that are never ordinary words, so a period after them never ends a sentence.
         * A missing entry only makes a sentence end where the abbreviation was. The same list as web/speech-text.js (tools/speech_sentences_checks.mjs compares them).
         */
        val ABBREVIATIONS = setOf(
            "e.g", "i.e", "u.s", "a.m", "p.m", "mr", "mrs", "ms", "mx", "dr", "dr.ssa", "prof", "proff", "jr", "sr", "vs", "etc", "approx", "inc", "ltd", "corp", "eg", "ie", "dept", "sgt", "rev", "hon",
            "sig", "sigg", "sig.ra", "sig.na", "sig.ri", "dott", "dott.ssa", "ing", "avv", "geom", "gent", "spett", "egr", "cfr", "es", "ecc", "pres", "mons", "ss", "fr", "lt",
        )
        /** Abbreviations that are also ordinary words or months: one only counts when a number follows ("art. 5", "Dec. 12"); "Turn it on." or "I set." still end the sentence. */
        val NUMBERED_ABBREVIATIONS = setOf(
            "art", "artt", "fig", "figg", "tab", "cap", "capp", "pag", "pagg", "pp", "p", "vol", "voll", "nr", "n", "num", "no", "nos", "sez", "ca", "tel", "cell", "ft", "mt",
            "jan", "feb", "mar", "apr", "jun", "jul", "aug", "sep", "sept", "oct", "nov", "dec", "gen", "mag", "giu", "lug", "ago", "set", "ott", "dic",
        )
    }
}
