package nodellm.gateway

import java.math.BigDecimal

/**
 * Spoken-text normalization (docs/speech.md, "Text preparation"): written forms that a voice reads badly become words of the
 * voice language: numbers (decimals, thousands, negatives), ordinals, percentages, currency, times, dates, common units and
 * abbreviations. Italian and English are supported; any other language is returned unchanged. Pure and deterministic.
 * Markdown is not handled here; [SpokenText] strips it first. Sentence punctuation is kept, so chunking still works.
 */
object SpeechTextPreparer {
    fun supports(language: String?): Boolean = SpeechLocales.of(language) != null

    fun normalize(text: String, language: String?): String = SpeechLocales.of(language)?.let { Normalizer(it).run(text) } ?: text

    private const val NUMBER = "((?:(?<![\\p{L}\\d.,])-)?\\d+(?:[.,]\\d+)*)"
    private const val GAP = "[ \\u00A0]?"
    private const val MAX_DIGITS = 15

    private val isoDate = Regex("(?<![\\d/.\\-])(\\d{4})-(\\d{2})-(\\d{2})(?!\\d)")
    private val slashDate = Regex("(?<![\\p{L}\\d/.\\-])(\\d{1,2})[/.\\-](\\d{1,2})[/.\\-](\\d{4})(?![\\p{L}\\d/]|[.\\-]\\d)")
    /** Day and month without a year ("12/05"): only a slash, and only when a component is written with two digits (see [Normalizer.run]). */
    private val shortSlashDate = Regex("(?<![\\p{L}\\d/.,:\\-])(\\d{1,2})/(\\d{1,2})(?![\\p{L}\\d/:]|[.,]\\d)")
    /** A dotted version ("1.4.0", "v1.4"); the optional "v" is dropped when spoken. Thousands groups are excluded in [Normalizer.version]. */
    private val version = Regex("(?<![\\p{L}\\d.,/:\\-])(v?)(\\d+(?:\\.\\d+)+)(?![\\p{L}\\d/:]|[.,]\\d)", RegexOption.IGNORE_CASE)
    private val time = Regex("(?<![\\d:.,])(\\d{1,2}):(\\d{2})(?::(\\d{2}))?(?:$GAP([ap])\\.?m\\.?(?![\\p{L}]))?(?!\\d)", RegexOption.IGNORE_CASE)
    private val percent = Regex("$NUMBER$GAP%")
    private val currencyBefore = Regex("([€\\$£])$GAP$NUMBER")
    private val currencyAfter = Regex("$NUMBER$GAP([€\\$£])")
    /** An amount followed by the currency written as a word or ISO code ("12,50 euro", "7 USD"): read like the symbol form. */
    private val currencyWord = Regex("$NUMBER$GAP(euros?|eur|dollari|dollaro|dollars?|usd|sterline|sterlina|pounds?|gbp)(?![\\p{L}\\d])", RegexOption.IGNORE_CASE)
    private val currencyWordSymbol = mapOf("euro" to "€", "euros" to "€", "eur" to "€", "dollari" to "$", "dollaro" to "$", "dollar" to "$", "dollars" to "$", "usd" to "$",
        "sterline" to "£", "sterlina" to "£", "pound" to "£", "pounds" to "£", "gbp" to "£")
    private val generic = Regex(NUMBER)
    /** Not part of a word, path, version, time or range: the number must start a token. */
    private const val TOKEN_START = "(?<![\\p{L}\\d.,/:\\-])"
    private val nextWord = Regex("^[ \\u00A0]+(\\p{L}+)(?![\\p{L}'’])")

    private class Parsed(val negative: Boolean, val whole: String, val fraction: String?)

    private class Normalizer(val locale: SpeechLocale) {
        private val unitPattern = Regex(NUMBER + GAP + "(" + locale.units.keys.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) } + ")(?![\\p{L}\\d²'’/])")
        /** Only a single digit numerator over a listed denominator ("1/2", "3/4"); dates, ratios and paths never reach here as fractions. */
        private val fractionPattern = Regex("$TOKEN_START([1-9])/(${alternatives(locale.fractions.keys.map(Int::toString))})(?![\\p{L}\\d/:\\-]|[.,]\\d)")
        private val magnitudePattern = locale.magnitudes.keys.partition { it.length > 1 }.let { (spaced, attached) ->
            Regex("$TOKEN_START$NUMBER(?:$GAP(${alternatives(spaced)})|(${alternatives(attached)}))(?![\\p{L}\\d²'’/])")
        }

        fun run(text: String): String {
            var t = text
            for ((pattern, spoken) in locale.abbreviations) t = pattern.replace(t, spoken)
            t = isoDate.replace(t) { m -> dateOf(m.groupValues[3].toInt(), m.groupValues[2].toInt(), m.groupValues[1].toInt()) ?: m.value }
            t = slashDate.replace(t) { m ->
                val dayMonth = locale.dayMonth(m.groupValues[1].toInt(), m.groupValues[2].toInt())
                dayMonth?.let { dateOf(it.first, it.second, m.groupValues[3].toInt()) } ?: m.value
            }
            t = shortSlashDate.replace(t) { m ->
                val twoDigits = m.groupValues[1].length == 2 || m.groupValues[2].length == 2
                val dayMonth = if (twoDigits) locale.dayMonth(m.groupValues[1].toInt(), m.groupValues[2].toInt()) else null
                dayMonth?.let { dateOf(it.first, it.second, null) } ?: m.value
            }
            t = time.replace(t) { m ->
                val hour = m.groupValues[1].toInt(); val minute = m.groupValues[2].toInt(); val second = m.groupValues[3].takeIf { it.isNotEmpty() }?.toInt()
                val meridiem = m.groupValues[4].takeIf { it.isNotEmpty() }?.lowercase()?.single()
                if (hour > 23 || (second ?: 0) > 59 || (meridiem != null && hour !in 1..12)) m.value else locale.time(hour, minute, second, meridiem)
            }
            t = currencyBefore.replace(t) { m -> currency(m.groupValues[1], m.groupValues[2]) ?: m.value }
            t = currencyAfter.replace(t) { m -> currency(m.groupValues[2], m.groupValues[1]) ?: m.value }
            // Only an amount with cents needs this: a whole amount before the word is read correctly by the number passes ("un milione di euro").
            t = currencyWord.replace(t) { m -> if (parse(m.groupValues[1])?.fraction == null) m.value else currency(currencyWordSymbol.getValue(m.groupValues[2].lowercase()), m.groupValues[1]) ?: m.value }
            t = percent.replace(t) { m -> speak(m.groupValues[1]) + locale.percent }
            t = version.replace(t) { m -> spokenVersion(m) ?: m.value }
            t = fractionPattern.replace(t) { m ->
                val unit = locale.fractions.getValue(m.groupValues[2].toInt())
                if (m.groupValues[1] == "1") unit.one else speak(m.groupValues[1]) + " " + unit.many
            }
            val beforeMagnitudes = t
            t = magnitudePattern.replace(beforeMagnitudes) { m ->
                val magnitude = locale.magnitudes.getValue(m.groupValues[2] + m.groupValues[3])
                magnitudeWords(m.groupValues[1], magnitude)?.let { withFollowingNoun(it, beforeMagnitudes, m.range.last + 1) } ?: m.value
            }
            t = unitPattern.replace(t) { m ->
                val unit = locale.units.getValue(m.groupValues[2])
                val parsed = parse(m.groupValues[1])
                if (parsed != null && !parsed.negative && parsed.fraction == null && parsed.whole == "1") unit.one else locale.counted(speak(m.groupValues[1]), unit.many)
            }
            t = locale.ordinalPattern.replace(t) { m -> m.groupValues[1].takeIf { it.length < MAX_DIGITS }?.let { locale.ordinal(it.toLong(), m.groupValues[2].lowercase()) } ?: m.value }
            val source = t
            return generic.replace(source) { m -> withFollowingNoun(speak(m.value), source, m.range.last + 1) }
        }

        private fun alternatives(options: List<String>): String = options.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) }

        /**
         * "5M" is "cinque milioni"; "10k" is "diecimila" (thousands spell out as one number when whole, else "2,555 mila" style).
         * Null when the number is not one number ("1.2.3k"), so the suffix is left as written.
         */
        private fun magnitudeWords(number: String, magnitude: SpokenMagnitude): String? {
            val parsed = parse(number) ?: return null
            val sign = if (parsed.negative) locale.minus + " " else ""
            if (magnitude.factor < 1_000_000L) {
                val scaled = BigDecimal("${parsed.whole}.${parsed.fraction ?: "0"}").multiply(BigDecimal.valueOf(magnitude.factor))
                if (scaled.stripTrailingZeros().scale() <= 0 && scaled < BigDecimal.TEN.pow(MAX_DIGITS)) return sign + locale.cardinal(scaled.toLong())
            }
            val singular = parsed.whole == "1" && parsed.fraction == null && !parsed.negative
            return if (singular) magnitude.words.one else speakParsed(parsed) + " " + magnitude.words.many
        }

        /** "1.000.000 persone" reads "un milione di persone": the connective goes after a million or billion count when a word follows. */
        private fun withFollowingNoun(spoken: String, text: String, end: Int): String {
            if (!locale.needsOf(spoken)) return spoken
            val next = nextWord.find(text.substring(end))?.groupValues?.get(1) ?: return spoken
            return if (next == locale.ofWord || next == locale.and) spoken else "$spoken ${locale.ofWord}"
        }

        private fun dateOf(day: Int, month: Int, year: Int?): String? =
            if (day in 1..31 && month in 1..12) locale.date(day, month, year) else null

        /**
         * "1.4.0" is "uno punto quattro punto zero" and "v1.4" is "uno punto quattro". A dotted number with exactly one dot and no "v" is a
         * decimal, and a number whose dot groups are all three digits ("1.234.567") is a thousands number: both return null and are left
         * to the number passes.
         */
        private fun spokenVersion(m: MatchResult): String? {
            val prefixed = m.groupValues[1].isNotEmpty()
            val parts = m.groupValues[2].split('.')
            if (!prefixed && parts.size < 3) return null
            if (!prefixed && parts.drop(1).all { it.length == 3 } && parts[0].length in 1..3 && !parts[0].startsWith("0")) return null
            return parts.joinToString(" ${locale.versionPoint} ") { speakDigits(it) }
        }

        private fun currency(symbol: String, number: String): String? {
            val parsed = parse(number) ?: return null
            val currency = locale.currencies.getValue(symbol)
            val whole = parsed.whole.takeIf { it.length < MAX_DIGITS && (it.length == 1 || !it.startsWith("0")) }?.toLong()
            val fraction = parsed.fraction
            val sign = if (parsed.negative) locale.minus + " " else ""
            if (whole == null || (fraction != null && fraction.length > 2)) return sign + speakParsed(parsed) + " " + currency.many
            val head = sign + if (whole == 1L && !parsed.negative) currency.one else locale.counted(locale.cardinal(whole), currency.many)
            val cents = fraction?.padEnd(2, '0')?.toInt() ?: 0
            if (cents == 0) return head
            val coin = locale.cents.getValue(symbol)
            // An empty plural is the colloquial form: "dodici euro e cinquanta", without naming the cent.
            return "$head ${locale.and} " + if (cents == 1) coin.one else (locale.cardinal(cents.toLong()) + " " + coin.many).trimEnd()
        }

        private fun speak(token: String): String = parse(token)?.let(::speakParsed) ?: token.split(Regex("[.,]")).joinToString(" ") { speakDigits(it) }

        private fun speakParsed(number: Parsed): String {
            val sign = if (number.negative) locale.minus + " " else ""
            val whole = speakDigits(number.whole)
            return sign + whole + (number.fraction?.let { " ${locale.point} ${locale.fraction(it)}" } ?: "")
        }

        private fun speakDigits(digits: String): String {
            val clean = digits.removePrefix("-")
            if (clean.length > MAX_DIGITS || (clean.length > 1 && clean.startsWith("0"))) return SpeechLocales.digitsOnly(clean, locale)
            return locale.cardinal(clean.toLong())
        }

        /** Reads "1.234,56" or "1,234.56" with the language's separators; shapes that are not one number (1.2.3) give null. */
        private fun parse(token: String): Parsed? {
            val negative = token.startsWith("-")
            val body = token.removePrefix("-")
            val separators = body.filter { it == '.' || it == ',' }
            if (separators.isEmpty()) return Parsed(negative, body, null)
            val parts = body.split('.', ',')
            fun grouped(list: List<String>) = list.first().length in 1..3 && !list.first().startsWith("0") && list.drop(1).all { it.length == 3 }
            if (separators.toSet().size == 1) {
                val separator = separators[0]
                if (separators.length == 1) {
                    val thousands = separator == locale.thousandsSeparator && parts[1].length == 3 && grouped(parts)
                    return if (thousands) Parsed(negative, parts.joinToString(""), null) else Parsed(negative, parts[0], parts[1])
                }
                return if (grouped(parts)) Parsed(negative, parts.joinToString(""), null) else null
            }
            val decimal = separators.last()
            val groups = parts.dropLast(1)
            return if (separators.dropLast(1).toSet().size == 1 && separators.dropLast(1)[0] != decimal && grouped(groups))
                Parsed(negative, groups.joinToString(""), parts.last()) else null
        }
    }
}
