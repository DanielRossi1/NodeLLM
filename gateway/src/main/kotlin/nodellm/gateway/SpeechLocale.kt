package nodellm.gateway

/** A unit or currency as spoken: [one] is the whole phrase for exactly 1 ("un chilometro"), [many] follows a number ("chilometri"). */
internal class SpokenUnit(val one: String, val many: String)

/** A magnitude suffix ("5M", "2,5 mld"): the number is multiplied by [factor] and [words] names the scale. */
internal class SpokenMagnitude(val factor: Long, val words: SpokenUnit)

/**
 * Language rules of the spoken-text preparer ([SpeechTextPreparer]). Pure and deterministic; one implementation per
 * language ([ItalianSpeech], [EnglishSpeech]), selected by [SpeechLocales.of].
 */
internal interface SpeechLocale {
    val decimalSeparator: Char
    val thousandsSeparator: Char
    val minus: String
    /** Spoken between the integer and fraction digits ("virgola", "point"). */
    val point: String
    /** Spoken between the parts of a dotted version ("uno punto quattro punto zero", "one point four point zero"). */
    val versionPoint: String
    val percent: String
    val codeOmitted: String
    val and: String
    /** Abbreviation pattern to its spoken form, applied first and in this order. */
    val abbreviations: List<Pair<Regex, String>>
    val units: Map<String, SpokenUnit>
    val currencies: Map<String, SpokenUnit>
    val cents: Map<String, SpokenUnit>
    /** Standalone fractions by denominator: [SpokenUnit.one] is "one half", [SpokenUnit.many] the plural after a numerator. */
    val fractions: Map<Int, SpokenUnit>
    /** Magnitude suffixes ("k", "M", "mln") to their scale. A suffix of one letter is written attached to the number only. */
    val magnitudes: Map<String, SpokenMagnitude>
    /** Connective between a count and a noun ("di" in "un milione di persone"), empty when the language has none. */
    val ofWord: String
    /** Matches number then ordinal suffix as groups 1 and 2. */
    val ordinalPattern: Regex

    /** True when [spoken] is a count that takes [ofWord] before a following noun ("un milione di"). */
    fun needsOf(spoken: String): Boolean = false

    /** A count followed by a noun: "due milioni di euro" in Italian, "two million euros" in English. */
    fun counted(spoken: String, noun: String): String = if (needsOf(spoken)) "$spoken $ofWord $noun" else "$spoken $noun"

    /** Whole number below 10^15. */
    fun cardinal(n: Long): String
    fun ordinal(n: Long, suffix: String): String
    /** Fraction digits (not empty) after the point. */
    fun fraction(digits: String): String
    /** A day and month, with the year when [year] is given ("12/05/2026", "12/05"). */
    fun date(day: Int, month: Int, year: Int?): String
    /** Day and month of a slash date written as [first]/[second], or null when it cannot be a date. */
    fun dayMonth(first: Int, second: Int): Pair<Int, Int>?
    /** [meridiem] is "a", "p" or null. */
    fun time(hour: Int, minute: Int, second: Int?, meridiem: Char?): String
}

internal object SpeechLocales {
    /** The rules for a language tag ("it", "it-IT", "en_US"), or null when the language has none (markdown stripping only). */
    fun of(language: String?): SpeechLocale? = when (language?.trim()?.lowercase()?.split('-', '_')?.first()) {
        "it" -> ItalianSpeech
        "en" -> EnglishSpeech
        else -> null
    }

    fun digitsOnly(digits: String, locale: SpeechLocale): String = digits.map { locale.cardinal((it - '0').toLong()) }.joinToString(" ")
}
