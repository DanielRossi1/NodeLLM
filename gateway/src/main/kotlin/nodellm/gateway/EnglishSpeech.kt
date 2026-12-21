package nodellm.gateway

internal object EnglishSpeech : SpeechLocale {
    override val decimalSeparator = '.'
    override val thousandsSeparator = ','
    override val minus = "minus"
    override val point = "point"
    override val versionPoint = "point"
    override val percent = " percent"
    override val codeOmitted = "Code omitted."
    override val and = "and"
    override val ofWord = "of"

    private val ones = listOf("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve", "thirteen",
        "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen")
    private val tens = listOf("", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")
    private val scales = listOf(1_000_000_000_000L to "trillion", 1_000_000_000L to "billion", 1_000_000L to "million", 1_000L to "thousand")
    private val months = listOf("January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December")
    private val irregular = mapOf("one" to "first", "two" to "second", "three" to "third", "five" to "fifth", "eight" to "eighth", "nine" to "ninth", "twelve" to "twelfth")

    private fun below100(n: Int): String = if (n < 20) ones[n] else tens[n / 10] + (if (n % 10 == 0) "" else "-" + ones[n % 10])

    private fun below1000(n: Int): String {
        val hundreds = n / 100
        val rest = n % 100
        return listOfNotNull(if (hundreds > 0) "${ones[hundreds]} hundred" else null, if (rest > 0 || hundreds == 0) below100(rest) else null).joinToString(" ")
    }

    override fun cardinal(n: Long): String {
        require(n in 0 until 1_000_000_000_000_000L) { "Out of range" }
        if (n == 0L) return "zero"
        val parts = ArrayList<String>()
        var rest = n
        for ((size, name) in scales) {
            val count = rest / size
            if (count > 0) { parts += (if (count < 1000) below1000(count.toInt()) else cardinal(count)) + " " + name; rest %= size }
        }
        if (rest > 0) parts += below1000(rest.toInt())
        return parts.joinToString(" ")
    }

    override fun ordinal(n: Long, suffix: String): String {
        if (n >= 1_000_000_000_000_000L) return cardinal(n)
        val words = cardinal(n)
        val split = words.lastIndexOfAny(charArrayOf(' ', '-')) + 1
        val head = words.substring(0, split)
        val last = words.substring(split)
        val spoken = irregular[last] ?: if (last.endsWith("y")) last.dropLast(1) + "ieth" else last + "th"
        return head + spoken
    }

    override fun fraction(digits: String): String = SpeechLocales.digitsOnly(digits, this)

    /** 1900 "nineteen hundred", 2005 "two thousand five", 2026 "twenty twenty-six", 1905 "nineteen oh five". */
    private fun year(year: Int): String {
        if (year !in 1000..9999) return cardinal(year.toLong())
        if (year % 1000 == 0) return cardinal(year.toLong())
        if (year in 2001..2009) return "two thousand ${ones[year % 10]}"
        val high = year / 100
        val low = year % 100
        return when {
            low == 0 -> "${cardinal(high.toLong())} hundred"
            low < 10 -> "${cardinal(high.toLong())} oh ${ones[low]}"
            else -> "${cardinal(high.toLong())} ${cardinal(low.toLong())}"
        }
    }

    override fun date(day: Int, month: Int, year: Int?): String =
        "${months[month - 1]} ${ordinal(day.toLong(), "th")}" + (year?.let { ", ${year(it)}" } ?: "")

    /** Month first (US order) when that is possible, else day first. */
    override fun dayMonth(first: Int, second: Int): Pair<Int, Int>? = when {
        first in 1..12 && second in 1..31 -> second to first
        first in 1..31 && second in 1..12 -> first to second
        else -> null
    }

    override fun time(hour: Int, minute: Int, second: Int?, meridiem: Char?): String {
        val seconds = second?.takeIf { it > 0 }?.let { " and ${cardinal(it.toLong())} ${if (it == 1) "second" else "seconds"}" } ?: ""
        val minutes = when { minute == 0 -> ""; minute < 10 -> " oh ${ones[minute]}"; else -> " ${cardinal(minute.toLong())}" }
        if (meridiem != null) {
            val h12 = if (hour % 12 == 0) 12 else hour % 12
            return cardinal(h12.toLong()) + minutes + " ${meridiem} m" + seconds
        }
        if (minute == 0 && second == null) return when { hour == 0 -> "midnight"; hour > 12 -> "${cardinal(hour.toLong())} hundred"; else -> "${cardinal(hour.toLong())} o'clock" }
        return cardinal(hour.toLong()) + minutes + seconds
    }

    override val abbreviations: List<Pair<Regex, String>> = listOf(
        "etc\\.(?=\\s+(?-i:\\p{Lu})|\\s*$)" to "et cetera.", "etc\\." to "et cetera", "e\\.g\\." to "for example", "i\\.e\\." to "that is",
        "mrs\\." to "missus", "mr\\." to "mister", "ms\\." to "miss", "dr\\." to "doctor", "prof\\." to "professor", "vs\\." to "versus",
        "approx\\." to "approximately", "no\\.\\s?(?=\\d)" to "number ",
    ).map { (pattern, spoken) -> Regex("(?<![\\p{L}])$pattern", RegexOption.IGNORE_CASE) to spoken }

    override val units: Map<String, SpokenUnit> = mapOf(
        "km/h" to SpokenUnit("one kilometer per hour", "kilometers per hour"), "m/s" to SpokenUnit("one meter per second", "meters per second"),
        "km²" to SpokenUnit("one square kilometer", "square kilometers"), "m²" to SpokenUnit("one square meter", "square meters"),
        "km" to SpokenUnit("one kilometer", "kilometers"), "m" to SpokenUnit("one meter", "meters"),
        "cm" to SpokenUnit("one centimeter", "centimeters"), "mm" to SpokenUnit("one millimeter", "millimeters"),
        "kg" to SpokenUnit("one kilogram", "kilograms"), "mg" to SpokenUnit("one milligram", "milligrams"), "g" to SpokenUnit("one gram", "grams"),
        "ml" to SpokenUnit("one milliliter", "milliliters"), "l" to SpokenUnit("one liter", "liters"),
        "°C" to SpokenUnit("one degree Celsius", "degrees Celsius"), "°F" to SpokenUnit("one degree Fahrenheit", "degrees Fahrenheit"), "°" to SpokenUnit("one degree", "degrees"),
        "KB" to SpokenUnit("one kilobyte", "kilobytes"), "kB" to SpokenUnit("one kilobyte", "kilobytes"), "MB" to SpokenUnit("one megabyte", "megabytes"),
        "GB" to SpokenUnit("one gigabyte", "gigabytes"), "TB" to SpokenUnit("one terabyte", "terabytes"),
        "KiB" to SpokenUnit("one kibibyte", "kibibytes"), "MiB" to SpokenUnit("one mebibyte", "mebibytes"),
        "GiB" to SpokenUnit("one gibibyte", "gibibytes"), "TiB" to SpokenUnit("one tebibyte", "tebibytes"),
        "Hz" to SpokenUnit("one hertz", "hertz"), "kHz" to SpokenUnit("one kilohertz", "kilohertz"), "MHz" to SpokenUnit("one megahertz", "megahertz"),
        "GHz" to SpokenUnit("one gigahertz", "gigahertz"), "W" to SpokenUnit("one watt", "watts"), "kW" to SpokenUnit("one kilowatt", "kilowatts"),
        "ms" to SpokenUnit("one millisecond", "milliseconds"), "min" to SpokenUnit("one minute", "minutes"), "h" to SpokenUnit("one hour", "hours"),
        "s" to SpokenUnit("one second", "seconds"),
    )
    override val fractions = mapOf(
        2 to SpokenUnit("one half", "halves"), 3 to SpokenUnit("one third", "thirds"), 4 to SpokenUnit("one quarter", "quarters"),
        5 to SpokenUnit("one fifth", "fifths"), 8 to SpokenUnit("one eighth", "eighths"),
    )
    override val magnitudes = mapOf(
        "k" to SpokenMagnitude(1_000, SpokenUnit("one thousand", "thousand")),
        "M" to SpokenMagnitude(1_000_000, SpokenUnit("one million", "million")),
        "bn" to SpokenMagnitude(1_000_000_000, SpokenUnit("one billion", "billion")),
    )
    override val currencies = mapOf("€" to SpokenUnit("one euro", "euros"), "$" to SpokenUnit("one dollar", "dollars"), "£" to SpokenUnit("one pound", "pounds"))
    override val cents = mapOf("€" to SpokenUnit("one cent", "cents"), "$" to SpokenUnit("one cent", "cents"), "£" to SpokenUnit("one penny", "pence"))
    override val ordinalPattern = Regex("(\\d+)(st|nd|rd|th)(?![\\p{L}\\d])", RegexOption.IGNORE_CASE)
}
