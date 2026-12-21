package nodellm.gateway

import java.util.Random

/** Spoken-text preparation: markdown to plain speech, then Italian and English normalization (pure). */
fun main() {
    fun it(text: String) = SpeechTextPreparer.normalize(text, "it")
    fun en(text: String) = SpeechTextPreparer.normalize(text, "en")
    fun eq(actual: String, expected: String) = check(actual == expected) { "expected '$expected' but got '$actual'" }

    // Italian cardinals, decimals, thousands, negatives.
    eq(it("3"), "tre"); eq(it("21"), "ventuno"); eq(it("28"), "ventotto"); eq(it("100"), "cento"); eq(it("123"), "centoventitré")
    eq(it("180"), "centottanta"); eq(it("1000"), "mille"); eq(it("1234"), "milleduecentotrentaquattro"); eq(it("2026"), "duemilaventisei")
    eq(it("1.234"), "milleduecentotrentaquattro"); eq(it("1.234.567"), "un milione duecentotrentaquattromilacinquecentosessantasette")
    eq(it("2000000"), "due milioni"); eq(it("1000000000"), "un miliardo"); eq(it("2003"), "duemilatré")
    eq(it("3,5"), "tre virgola cinque"); eq(it("0,25"), "zero virgola venticinque"); eq(it("3,05"), "tre virgola zero cinque")
    eq(it("3,14159"), "tre virgola uno quattro uno cinque nove"); eq(it("1.234,56"), "milleduecentotrentaquattro virgola cinquantasei")
    eq(it("-5"), "meno cinque"); eq(it("10-20"), "dieci-venti"); eq(it("007"), "zero zero sette")
    eq(it("Ci sono 12 gatti."), "Ci sono dodici gatti."); eq(it("Costa 5."), "Costa cinque.")
    eq(it("1.2.3"), "uno punto due punto tre")
    eq(it("12345678901234567890"), "uno due tre quattro cinque sei sette otto nove zero uno due tre quattro cinque sei sette otto nove zero")

    // Italian ordinals, percentages, currency, times, dates, units, abbreviations.
    eq(it("1º"), "primo"); eq(it("2ª"), "seconda"); eq(it("10º"), "decimo"); eq(it("11º"), "undicesimo"); eq(it("21º"), "ventunesimo")
    eq(it("23º"), "ventitreesimo"); eq(it("100º"), "centesimo")
    eq(it("50%"), "cinquanta per cento"); eq(it("3,5 %"), "tre virgola cinque per cento")
    eq(it("12 €"), "dodici euro"); eq(it("€ 3,50"), "tre euro e cinquanta"); eq(it("12,50 euro"), "dodici euro e cinquanta"); eq(it("€ 12,50"), "dodici euro e cinquanta"); eq(it("Costa 12,50 EUR."), "Costa dodici euro e cinquanta."); eq(it("0,01 euro"), "zero euro e un centesimo"); eq(it("12 euro"), "dodici euro"); eq(it("1 €"), "un euro"); eq(it("$5"), "cinque dollari")
    eq(it("1.234,00 €"), "milleduecentotrentaquattro euro"); eq(it("£1,01"), "una sterlina e un penny")
    eq(it("Alle 14:30."), "Alle quattordici e trenta."); eq(it("09:05"), "nove e cinque"); eq(it("14:00"), "quattordici"); eq(it("00:00"), "mezzanotte")
    eq(it("25:61"), "venticinque:sessantuno")
    eq(it("18/12/2026"), "diciotto dicembre duemilaventisei"); eq(it("1/1/2027"), "primo gennaio duemilaventisette"); eq(it("2026-12-18"), "diciotto dicembre duemilaventisei")
    eq(it("5 km"), "cinque chilometri"); eq(it("1 km"), "un chilometro"); eq(it("2,5kg"), "due virgola cinque chilogrammi"); eq(it("21 °C"), "ventuno gradi Celsius")
    eq(it("512 MB e 8 GB"), "cinquecentododici megabyte e otto gigabyte"); eq(it("90 km/h"), "novanta chilometri orari"); eq(it("1 h"), "un'ora")
    eq(it("3 mesi"), "tre mesi"); eq(it("2 l'anno"), "due l'anno")
    eq(it("Es. questo, ecc."), "ad esempio questo, eccetera."); eq(it("ecc. e altro"), "eccetera e altro"); eq(it("Dott. Rossi"), "dottor Rossi")
    eq(it("la sig.ra Bianchi"), "la signora Bianchi"); eq(it("la dott.ssa Verdi"), "la dottoressa Verdi")
    eq(it("Maria & Luca"), "Maria & Luca")

    // English.
    eq(en("0"), "zero"); eq(en("21"), "twenty-one"); eq(en("123"), "one hundred twenty-three"); eq(en("1,234"), "one thousand two hundred thirty-four")
    eq(en("1,000,000"), "one million"); eq(en("3.5"), "three point five"); eq(en("-4"), "minus four"); eq(en("3,5"), "three point five")
    eq(en("1st"), "first"); eq(en("2nd"), "second"); eq(en("21st"), "twenty-first"); eq(en("12th"), "twelfth"); eq(en("20th"), "twentieth"); eq(en("100th"), "one hundredth")
    eq(en("50%"), "fifty percent"); eq(en("$3.50"), "three dollars and fifty cents"); eq(en("$12.50"), "twelve dollars and fifty cents"); eq(en("12.50 dollars"), "twelve dollars and fifty cents"); eq(en("$1"), "one dollar"); eq(en("€2"), "two euros"); eq(en("5 €"), "five euros")
    eq(en("at 14:30"), "at fourteen thirty"); eq(en("9:05"), "nine oh five"); eq(en("3:30 pm"), "three thirty p m"); eq(en("14:00"), "fourteen hundred"); eq(en("9:00"), "nine o'clock")
    eq(en("12/18/2026"), "December eighteenth, twenty twenty-six"); eq(en("18/12/2026"), "December eighteenth, twenty twenty-six")
    eq(en("2005-03-01"), "March first, two thousand five")
    eq(en("5 km"), "five kilometers"); eq(en("1 kg"), "one kilogram"); eq(en("21°C"), "twenty-one degrees Celsius"); eq(en("16 GB"), "sixteen gigabytes")
    eq(en("e.g. this"), "for example this"); eq(en("Dr. Smith"), "doctor Smith"); eq(en("apples, etc."), "apples, et cetera."); eq(en("No. 5"), "number five")

    // Degrees (already read as "gradi"): signed, spaced and singular forms.
    eq(it("25°"), "venticinque gradi"); eq(it("25 °C"), "venticinque gradi Celsius"); eq(it("-3°C"), "meno tre gradi Celsius")
    eq(it("1 °C"), "un grado Celsius"); eq(it("0°"), "zero gradi"); eq(en("25°C"), "twenty-five degrees Celsius"); eq(en("-3°C"), "minus three degrees Celsius")

    // Standalone fractions: one half, three quarters, two thirds; only a single digit numerator over a listed denominator.
    eq(it("1/2"), "un mezzo"); eq(it("3/4"), "tre quarti"); eq(it("2/3"), "due terzi"); eq(it("Ne resta 1/8."), "Ne resta un ottavo.")
    eq(en("1/2"), "one half"); eq(en("3/4"), "three quarters"); eq(en("2/3"), "two thirds")
    eq(it("3/4/2026"), "tre aprile duemilaventisei"); eq(it("https://x.org/1/2"), "https://x.org/uno/due"); eq(it("/usr/1/2"), "/usr/uno/due")
    eq(it("a1/2b"), "auno/dueb"); eq(it("10:30"), "dieci e trenta"); eq(en("10:30"), "ten thirty")

    // Short dates without a year: a slash with a two-digit (or leading-zero) component is a day and month; "1/2" stays a fraction.
    eq(it("12/05"), "dodici maggio"); eq(it("05/12"), "cinque dicembre"); eq(it("1/08"), "primo agosto"); eq(it("18/12"), "diciotto dicembre")
    eq(it("Il 12/05."), "Il dodici maggio."); eq(it("1/12"), "primo dicembre"); eq(it("1/2"), "un mezzo"); eq(it("1/8"), "un ottavo")
    eq(it("12/05/2026"), "dodici maggio duemilaventisei"); eq(it("18/12/2026."), "diciotto dicembre duemilaventisei.")
    check(!it("https://x.org/12/05").contains("maggio")) { "a URL path is not a date" }
    check(!it("v12/05x").contains("maggio") && !it("12/05/x").contains("maggio")) { "a path or word around the slash is not a date" }
    eq(en("12/05"), "December fifth"); eq(en("05/12"), "May twelfth"); eq(en("18/12"), "December eighteenth"); eq(en("1/2"), "one half")
    eq(en("12/05/2026"), "December fifth, twenty twenty-six"); eq(en("Due 12/05."), "Due December fifth.")

    // Dotted versions: two or more dots, or a leading "v" with one dot. A group of exactly three digits after each dot is thousands.
    eq(it("1.4.0"), "uno punto quattro punto zero"); eq(en("1.4.0"), "one point four point zero"); eq(it("v1.4"), "uno punto quattro")
    eq(en("v1.4"), "one point four"); eq(it("Versione 2.10.1."), "Versione due punto dieci punto uno."); eq(it("1.04.0"), "uno punto zero quattro punto zero")
    eq(it("1.234.5"), "uno punto duecentotrentaquattro punto cinque"); eq(en("1.2.3"), "one point two point three")
    eq(it("1.000.000"), "un milione"); eq(it("1.234"), "milleduecentotrentaquattro"); eq(it("1.234.567"), "un milione duecentotrentaquattromilacinquecentosessantasette")
    eq(it("1.4"), "uno virgola quattro"); eq(en("1.4"), "one point four"); eq(en("1,000,000.5"), "one million point five")
    eq(it("1.4.0-beta"), "uno punto quattro punto zero-beta"); eq(it("10:30 v2.0.1"), "dieci e trenta due punto zero punto uno")

    // Magnitude suffixes: M, k, mln, mld (Italian) and M, k, bn (English); units such as MB and MiB keep their meaning.
    eq(it("5M"), "cinque milioni"); eq(it("2,5 mld"), "due virgola cinque miliardi"); eq(it("10k"), "diecimila"); eq(it("3 mln"), "tre milioni")
    eq(it("1k"), "mille"); eq(it("1 mld"), "un miliardo"); eq(it("1,5M"), "uno virgola cinque milioni"); eq(it("2.5k"), "duemilacinquecento")
    eq(it("-5M"), "meno cinque milioni"); eq(it("5m"), "cinque metri"); eq(it("5 MB"), "cinque megabyte"); eq(it("5MB"), "cinque megabyte")
    eq(it("5 MiB"), "cinque mebibyte"); eq(it("5 M"), "cinque M")
    eq(en("5M"), "five million"); eq(en("2.5bn"), "two point five billion"); eq(en("10k"), "ten thousand"); eq(en("2.5k"), "two thousand five hundred")
    eq(en("5 MiB"), "five mebibytes"); eq(en("5 MB"), "five megabytes")

    // Million and billion agreement: "un milione", "due milioni", and "di" before a following noun.
    eq(it("1000000"), "un milione"); eq(it("2000000"), "due milioni"); eq(it("1.000.000 persone"), "un milione di persone")
    eq(it("2000000 persone"), "due milioni di persone"); eq(it("1.000.000.000 euro"), "un miliardo di euro"); eq(it("2.000.000 €"), "due milioni di euro")
    eq(it("1.000.000 €"), "un milione di euro"); eq(it("1.000.000 km"), "un milione di chilometri"); eq(it("1.000.000 e mezzo"), "un milione e mezzo")
    eq(it("1.234.567 persone"), "un milione duecentotrentaquattromilacinquecentosessantasette persone"); eq(it("1,5 milioni"), "uno virgola cinque milioni")
    eq(en("1,000,000 people"), "one million people"); eq(en("2,000,000 kilometers"), "two million kilometers")

    // Unknown language: nothing changes here, and SpokenText still strips markdown.
    eq(SpeechTextPreparer.normalize("12 km", "fr"), "12 km"); eq(SpeechTextPreparer.normalize("12 km", null), "12 km")
    check(!SpeechTextPreparer.supports("de") && SpeechTextPreparer.supports("it-IT") && SpeechTextPreparer.supports("EN_us"))
    check(SpokenText.sentences("**Ciao** 12 km", "fr") == listOf("Ciao 12 km"))

    // Markdown to speech.
    val answer = "# Titolo\n\n**Ciao** _mondo_, vedi [la guida](https://x.org/a) e https://x.org.\n\n- primo punto\n- secondo punto\n\n1. uno\n2. due\n\n" +
        "```kotlin\nval a = 1\n```\n\n| a | b |\n|---|---|\n| 1 | 2 |\n\nFine \uD83D\uDE00 `x`."
    check(SpokenText.sentences(answer, "it") == listOf("Titolo", "Ciao mondo, vedi la guida e", "primo punto", "secondo punto", "uno", "due", "Codice omesso.", "Fine ."))
    { "${SpokenText.sentences(answer, "it")}" }
    check(SpokenText.sentences("```a```\n```b```", "en") == listOf("Code omitted.")) { "consecutive code blocks are announced once" }
    check(SpokenText.sentences("```a```", null).isEmpty())
    check(SpokenText.sentences("Costa $5 e $6.", "it") == listOf("Costa cinque dollari e sei dollari.")) { "${SpokenText.sentences("Costa $5 e $6.", "it")}" }
    check(SpokenText.sentences("Formula \$x^2\$ ok.", "it") == listOf("Formula ok."))
    check(SpokenText.sentences("<b>grassetto</b> snake_case", "it") == listOf("grassetto snake case"))
    check(SpokenText.sentences("---\nTesto\n***", "it") == listOf("Testo"))
    check(SpokenText.plain("Prima 1,5. Poi 2.", "it") == "Prima uno virgola cinque. Poi due.")

    // Sentence boundaries survive normalization, so chunking is unchanged.
    check(SpokenText.sentences("Sono le 14:30. Costa 3,50 €! Va bene? Il 18/12/2026 si parte.", "it").size == 4)
    check(SpeechChunks.plan(SpokenText.sentences("Uno 1. Due 2. Tre 3.", "it")) == listOf("Uno uno. Due due. Tre tre."))
    check(SpokenText.sentences("x ".repeat(400) + "12 km", "it").all { it.length <= SpokenText.MAXIMUM_SENTENCE })

    // Property: for Italian the result never holds markdown symbols or digits, whatever the input.
    val alphabet = "ab 019,.:%/-€\$°ºª*_#`~|[]()<>!?\n+= kmh\\^&"
    val random = Random(20261218)
    val pieces = listOf("**", "# ", "- ", "1. ", "```", "[a](u)", "12 km", "3,5", "14:30", "18/12/2026", "€ 4,20", "50%", "1.234", "😀", "$", "ecc.", "21°C", "2º", "\n")
    repeat(3000) { round ->
        val text = if (round % 2 == 0) String(CharArray(random.nextInt(60)) { alphabet[random.nextInt(alphabet.length)] })
            else List(random.nextInt(12)) { pieces[random.nextInt(pieces.size)] + (if (random.nextBoolean()) " " else "") + "x" }.joinToString(" ")
        val spoken = SpokenText.plain(text, "it")
        check(spoken.none { it in "*#_~`|[]<>\\^" || it in '0'..'9' }) { "markup or digit left in '$spoken' from '$text'" }
    }
    // The same input never gives two different outputs (deterministic).
    check(SpokenText.plain(answer, "it") == SpokenText.plain(answer, "it"))
    println("speech text preparer checks passed")
}
