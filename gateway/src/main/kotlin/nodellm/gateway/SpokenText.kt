package nodellm.gateway

/**
 * Turns a finished markdown answer into sentences a voice can read: code, URLs, images, tables, formulas, emoji and markup are
 * dropped and the words are kept. With a [language] that [SpeechTextPreparer] knows, written numbers, dates, times, currency,
 * units and abbreviations are also turned into words and a code block becomes a short "code omitted" sentence; any other
 * language only gets the markdown stripping. Pure; the browser has its own equivalent (web/speech-text.js) for the same job.
 */
object SpokenText {
    const val MAXIMUM_SENTENCE = 300
    private val fenced = Regex("(?s)(```|~~~).*?(\\1|$)")
    private val image = Regex("!\\[[^\\]]*]\\([^)]*\\)")
    private val link = Regex("\\[([^\\]]*)]\\([^)]*\\)")
    private val url = Regex("https?://\\S+")
    private val inlineCode = Regex("`[^`\\n]*`")
    private val display = Regex("(?s)\\$\\$.*?\\$\\$")
    /** A formula has no space inside its delimiters and no word character after the closing one, so "$5 and $6" is not one. */
    private val inline = Regex("(?<![\\w$])\\$(?=[^\\s$])[^$\\n]*[^\\s$]\\$(?![\\w$])")
    private val tableRow = Regex("(?m)^\\s*\\|.*$")
    private val rule = Regex("(?m)^\\s*(?:([-*_])\\s*){3,}$|^\\s*=+\\s*$")
    private val html = Regex("</?[A-Za-z][^>\\n]*>")
    private val footnote = Regex("\\[\\^[^\\]]*]")
    private val marker = Regex("(?m)^\\s{0,3}(#{1,6}\\s+|>\\s?|[-*+]\\s+|\\d{1,3}[.)]\\s+)")
    private val emoji = Regex("[\\x{1F000}-\\x{1FAFF}\\x{2190}-\\x{21FF}\\x{2300}-\\x{23FF}\\x{2600}-\\x{27BF}\\x{2B00}-\\x{2BFF}\\x{FE00}-\\x{FE0F}\\x{200D}\\x{20E3}\\x{E0020}-\\x{E007F}]")
    private val wordUnderscore = Regex("(?<=[\\p{L}\\d])_(?=[\\p{L}\\d])")
    private val emphasis = Regex("[*_~]{1,3}")
    private val leftoverMarkup = Regex("[`#|\\[\\]<>\\\\^]")
    private val boundary = Regex("(?<=[.!?…。！？])\\s+|\\n+")

    fun sentences(markdown: String, language: String? = null): List<String> {
        val locale = SpeechLocales.of(language)
        var text = markdown.replace("\r", "")
        text = fenced.replace(text) { locale?.let { "\n${it.codeOmitted}\n" } ?: " " }
        for (drop in listOf(display, image, tableRow, rule, inlineCode, inline, footnote, html)) text = drop.replace(text, " ")
        text = link.replace(text) { it.groupValues[1] }
        text = url.replace(text, " ")
        text = marker.replace(text, "")
        text = emoji.replace(text, "")
        text = wordUnderscore.replace(text, " ")
        text = emphasis.replace(text, "")
        text = leftoverMarkup.replace(text, "")
        text = SpeechTextPreparer.normalize(text, language)
        val parts = text.split(boundary).map { it.replace(Regex("\\s+"), " ").trim() }.filter { sentence -> sentence.any(Char::isLetterOrDigit) }.flatMap(::cut)
        return parts.filterIndexed { index, sentence -> index == 0 || sentence != parts[index - 1] || locale?.codeOmitted != sentence }
    }

    /** The prepared text as one string (sentences joined by a space), for callers that synthesise it in one request. */
    fun plain(markdown: String, language: String? = null): String = sentences(markdown, language).joinToString(" ")

    /** Sentences longer than [MAXIMUM_SENTENCE] are cut at the last space before the limit. */
    private fun cut(sentence: String): List<String> {
        if (sentence.length <= MAXIMUM_SENTENCE) return listOf(sentence)
        val parts = ArrayList<String>()
        var rest = sentence
        while (rest.length > MAXIMUM_SENTENCE) {
            val at = rest.lastIndexOf(' ', MAXIMUM_SENTENCE).takeIf { it > 0 } ?: MAXIMUM_SENTENCE
            parts.add(rest.substring(0, at).trim()); rest = rest.substring(at).trim()
        }
        if (rest.isNotEmpty()) parts.add(rest)
        return parts
    }
}
