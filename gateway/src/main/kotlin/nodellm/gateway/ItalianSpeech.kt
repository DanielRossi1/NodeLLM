package nodellm.gateway

internal object ItalianSpeech : SpeechLocale {
    override val decimalSeparator = ','
    override val thousandsSeparator = '.'
    override val minus = "meno"
    override val point = "virgola"
    override val versionPoint = "punto"
    override val percent = " per cento"
    override val codeOmitted = "Codice omesso."
    override val and = "e"
    override val ofWord = "di"

    private val ones = listOf("zero", "uno", "due", "tre", "quattro", "cinque", "sei", "sette", "otto", "nove", "dieci", "undici", "dodici", "tredici",
        "quattordici", "quindici", "sedici", "diciassette", "diciotto", "diciannove")
    private val tens = listOf("", "", "venti", "trenta", "quaranta", "cinquanta", "sessanta", "settanta", "ottanta", "novanta")
    private val ordinals = listOf("", "primo", "secondo", "terzo", "quarto", "quinto", "sesto", "settimo", "ottavo", "nono", "decimo")
    private val months = listOf("gennaio", "febbraio", "marzo", "aprile", "maggio", "giugno", "luglio", "agosto", "settembre", "ottobre", "novembre", "dicembre")

    private fun below100(n: Int): String {
        if (n < 20) return ones[n]
        val ten = tens[n / 10]
        val unit = n % 10
        if (unit == 0) return ten
        return (if (unit == 1 || unit == 8) ten.dropLast(1) else ten) + ones[unit]
    }

    private fun below1000(n: Int): String {
        val hundreds = n / 100
        val rest = n % 100
        if (hundreds == 0) return below100(rest)
        val hundred = if (hundreds == 1) "cento" else ones[hundreds] + "cento"
        if (rest == 0) return hundred
        return (if (rest in 80..89) hundred.dropLast(1) else hundred) + below100(rest)
    }

    private fun below1e6(n: Long): String {
        if (n < 1000) return below1000(n.toInt())
        val thousands = n / 1000
        val rest = (n % 1000).toInt()
        return (if (thousands == 1L) "mille" else below1000(thousands.toInt()) + "mila") + (if (rest == 0) "" else below1000(rest))
    }

    override fun cardinal(n: Long): String {
        require(n in 0 until 1_000_000_000_000_000L) { "Out of range" }
        if (n == 0L) return "zero"
        val parts = ArrayList<String>()
        val billions = n / 1_000_000_000
        val millions = (n / 1_000_000) % 1000
        val rest = n % 1_000_000
        if (billions > 0) parts += if (billions == 1L) "un miliardo" else below1e6(billions) + " miliardi"
        if (millions > 0) parts += if (millions == 1L) "un milione" else below1000(millions.toInt()) + " milioni"
        if (rest > 0) parts += below1e6(rest)
        val text = parts.joinToString(" ")
        return if (text.endsWith("tre") && text.length > 3) text.dropLast(3) + "tré" else text
    }

    /** "un milione" and "due miliardi" are followed by "di" before a noun ("due milioni di persone"). */
    override fun needsOf(spoken: String): Boolean = listOf("milione", "milioni", "miliardo", "miliardi").any { spoken.endsWith(it) }

    override fun ordinal(n: Long, suffix: String): String {
        val feminine = suffix == "ª"
        val word = when {
            n in 1..10 -> ordinals[n.toInt()]
            n in 11..999_999 -> {
                val base = cardinal(n)
                when {
                    base.endsWith("tré") -> base.dropLast(1) + "eesimo"
                    base.endsWith("sei") -> base + "esimo"
                    else -> base.dropLast(1) + "esimo"
                }
            }
            else -> return cardinal(n)
        }
        return if (feminine) word.dropLast(1) + "a" else word
    }

    override fun fraction(digits: String): String {
        val zeros = digits.takeWhile { it == '0' }
        val rest = digits.drop(zeros.length)
        if (rest.length > 2) return SpeechLocales.digitsOnly(digits, this)
        val spokenZeros = zeros.map { "zero" }
        return (spokenZeros + listOfNotNull(rest.takeIf { it.isNotEmpty() }?.let { cardinal(it.toLong()) })).joinToString(" ")
    }

    override fun date(day: Int, month: Int, year: Int?): String =
        "${if (day == 1) "primo" else cardinal(day.toLong())} ${months[month - 1]}" + (year?.let { " ${cardinal(it.toLong())}" } ?: "")

    override fun dayMonth(first: Int, second: Int): Pair<Int, Int>? = if (first in 1..31 && second in 1..12) first to second else null

    override fun time(hour: Int, minute: Int, second: Int?, meridiem: Char?): String {
        val h = when { meridiem == 'p' && hour < 12 -> hour + 12; meridiem == 'a' && hour == 12 -> 0; else -> hour }
        val seconds = second?.takeIf { it > 0 }?.let { " e ${cardinal(it.toLong())} ${if (it == 1) "secondo" else "secondi"}" } ?: ""
        if (h == 0 && minute == 0 && second == null) return "mezzanotte"
        return cardinal(h.toLong()) + (if (minute > 0) " e ${cardinal(minute.toLong())}" else "") + seconds
    }

    override val abbreviations: List<Pair<Regex, String>> = listOf(
        "ecc\\.(?=\\s+(?-i:\\p{Lu})|\\s*$)" to "eccetera.", "ecc\\." to "eccetera",
        "dott\\.ssa" to "dottoressa", "dott\\." to "dottor", "sig\\.ra" to "signora", "sig\\.na" to "signorina", "sig\\." to "signor",
        "prof\\.ssa" to "professoressa", "prof\\." to "professor", "ing\\." to "ingegner", "avv\\." to "avvocato", "es\\." to "ad esempio",
        "pag\\." to "pagina", "tel\\." to "telefono", "ca\\." to "circa",
    ).map { (pattern, spoken) -> Regex("(?<![\\p{L}])$pattern", RegexOption.IGNORE_CASE) to spoken }

    override val units: Map<String, SpokenUnit> = mapOf(
        "km/h" to SpokenUnit("un chilometro orario", "chilometri orari"), "m/s" to SpokenUnit("un metro al secondo", "metri al secondo"),
        "km²" to SpokenUnit("un chilometro quadrato", "chilometri quadrati"), "m²" to SpokenUnit("un metro quadrato", "metri quadrati"),
        "km" to SpokenUnit("un chilometro", "chilometri"), "m" to SpokenUnit("un metro", "metri"),
        "cm" to SpokenUnit("un centimetro", "centimetri"), "mm" to SpokenUnit("un millimetro", "millimetri"),
        "kg" to SpokenUnit("un chilogrammo", "chilogrammi"), "mg" to SpokenUnit("un milligrammo", "milligrammi"), "g" to SpokenUnit("un grammo", "grammi"),
        "ml" to SpokenUnit("un millilitro", "millilitri"), "l" to SpokenUnit("un litro", "litri"),
        "°C" to SpokenUnit("un grado Celsius", "gradi Celsius"), "°F" to SpokenUnit("un grado Fahrenheit", "gradi Fahrenheit"), "°" to SpokenUnit("un grado", "gradi"),
        "KB" to SpokenUnit("un kilobyte", "kilobyte"), "kB" to SpokenUnit("un kilobyte", "kilobyte"), "MB" to SpokenUnit("un megabyte", "megabyte"),
        "GB" to SpokenUnit("un gigabyte", "gigabyte"), "TB" to SpokenUnit("un terabyte", "terabyte"),
        "KiB" to SpokenUnit("un kibibyte", "kibibyte"), "MiB" to SpokenUnit("un mebibyte", "mebibyte"),
        "GiB" to SpokenUnit("un gibibyte", "gibibyte"), "TiB" to SpokenUnit("un tebibyte", "tebibyte"),
        "Hz" to SpokenUnit("un hertz", "hertz"), "kHz" to SpokenUnit("un chilohertz", "chilohertz"), "MHz" to SpokenUnit("un megahertz", "megahertz"),
        "GHz" to SpokenUnit("un gigahertz", "gigahertz"), "W" to SpokenUnit("un watt", "watt"), "kW" to SpokenUnit("un chilowatt", "chilowatt"),
        "ms" to SpokenUnit("un millisecondo", "millisecondi"), "min" to SpokenUnit("un minuto", "minuti"), "h" to SpokenUnit("un'ora", "ore"),
        "s" to SpokenUnit("un secondo", "secondi"),
    )
    override val fractions = mapOf(
        2 to SpokenUnit("un mezzo", "mezzi"), 3 to SpokenUnit("un terzo", "terzi"), 4 to SpokenUnit("un quarto", "quarti"),
        5 to SpokenUnit("un quinto", "quinti"), 8 to SpokenUnit("un ottavo", "ottavi"),
    )
    override val magnitudes = mapOf(
        "k" to SpokenMagnitude(1_000, SpokenUnit("mille", "mila")),
        "M" to SpokenMagnitude(1_000_000, SpokenUnit("un milione", "milioni")), "mln" to SpokenMagnitude(1_000_000, SpokenUnit("un milione", "milioni")),
        "mld" to SpokenMagnitude(1_000_000_000, SpokenUnit("un miliardo", "miliardi")),
    )
    override val currencies = mapOf("€" to SpokenUnit("un euro", "euro"), "$" to SpokenUnit("un dollaro", "dollari"), "£" to SpokenUnit("una sterlina", "sterline"))
    override val cents = mapOf("€" to SpokenUnit("un centesimo", ""), "$" to SpokenUnit("un centesimo", ""), "£" to SpokenUnit("un penny", "penny"))
    override val ordinalPattern = Regex("(\\d+)([ºª])")
}
