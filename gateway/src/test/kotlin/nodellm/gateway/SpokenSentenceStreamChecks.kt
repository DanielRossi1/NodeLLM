package nodellm.gateway

/**
 * The sentence cutter of the streamed answer (docs/speech.md, "Speaking while the model writes"): whole sentences at `. ! ? …` and paragraph breaks, never inside
 * numbers, abbreviations, URLs, file names, code blocks or list markers; short ones merge; very long ones are cut at a comma; reasoning and tool-call markup never reach it;
 * the remainder is flushed on finish; feeding the same text in pieces of any size gives the same sentences as feeding it at once.
 */
fun main() {
    fun batch(text: String, language: String? = null): List<String> = SpokenSentenceStream(language).let { it.update(text) + it.finish(text) }
    /** The text grown by [step] characters at a time, as a streaming model would write it. */
    fun grown(text: String, step: Int, language: String? = null): List<String> {
        val stream = SpokenSentenceStream(language)
        val out = ArrayList<String>()
        var at = 0
        while (at < text.length) { at = minOf(text.length, at + step); out += stream.update(text.substring(0, at).trimEnd()) }
        return out + stream.finish(text)
    }
    fun same(text: String, expected: List<String>, language: String? = null) {
        check(batch(text, language) == expected) { "batch: ${batch(text, language)} != $expected" }
        for (step in listOf(1, 2, 3, 7, 25)) check(grown(text, step, language) == expected) { "step $step: ${grown(text, step, language)} != $expected" }
    }

    // Italian: abbreviations and numbers do not end a sentence; a short last sentence is flushed alone.
    same("Ciao, sono qui per aiutarti. Il valore di pi greco è 3.14 e costa 1.000 euro. Vedi es. questo caso, ecc. e basta. Fine della prova!",
        listOf("Ciao, sono qui per aiutarti.", "Il valore di pi greco è 3.14 e costa 1.000 euro.", "Vedi es. questo caso, ecc. e basta.", "Fine della prova!"))
    same("Il Sig. Rossi e la Dott.ssa Bianchi sono arrivati. Hanno chiesto di J. Smith? Nessuno ha risposto...  Poi tutto è finito bene.",
        listOf("Il Sig. Rossi e la Dott.ssa Bianchi sono arrivati.", "Hanno chiesto di J. Smith?", "Nessuno ha risposto...", "Poi tutto è finito bene."))

    // English: titles, dotted abbreviations, URLs and file names; a short sentence waits and is spoken with the next one.
    same("Dr. Smith met Mr. Jones at 5 p.m. today, e.g. in the lobby. Visit https://example.com/a.b?x=1 for details. Open main.kt now. Done.",
        listOf("Dr. Smith met Mr. Jones at 5 p.m. today, e.g. in the lobby.", "Visit for details. Open main.kt now.", "Done."))

    // Paragraph breaks, list items (numbers are markers, not full stops) and headings end at their line.
    same("Ecco i passi:\n1. Apri il file di configurazione\n2. Modifica il valore indicato\n\nPoi salva tutto e riavvia il servizio.",
        listOf("Ecco i passi: Apri il file di configurazione", "Modifica il valore indicato", "Poi salva tutto e riavvia il servizio."))
    same("## Risultato finale\nIl calcolo è terminato senza errori.\n- primo punto della lista\n- secondo punto della lista",
        listOf("Risultato finale Il calcolo è terminato senza errori.", "primo punto della lista", "secondo punto della lista"))

    // A soft line wrap inside a paragraph is not a boundary.
    same("Questa frase è scritta su due righe\ncon un a capo morbido nel mezzo.", listOf("Questa frase è scritta su due righe con un a capo morbido nel mezzo."))

    // Code blocks are never read and never cut: an unclosed one waits, a closed one disappears (or becomes the "code omitted" sentence of the language).
    same("Ecco il codice di esempio:\n```kotlin\nval x = 1. Poi 2.\nprintln(x)\n```\nQuesto è tutto per ora.", listOf("Ecco il codice di esempio:", "Questo è tutto per ora."))
    run {
        val stream = SpokenSentenceStream()
        check(stream.update("Ecco il codice di esempio:\n```kotlin\nval x = 1. Poi 2.\nprint") == listOf("Ecco il codice di esempio:")) { "text before the block is read, the open block waits" }
        check(stream.update("Ecco il codice di esempio:\n```kotlin\nval x = 1. Poi 2.\nprintln(x)\n```\nFine del discorso qui.").isEmpty())
        check(stream.finish("Ecco il codice di esempio:\n```kotlin\nval x = 1. Poi 2.\nprintln(x)\n```\nFine del discorso qui.") == listOf("Fine del discorso qui."))
    }
    check(batch("Spiego bene la cosa.\n```\nnon chiuso", "it") == listOf("Spiego bene la cosa.")) { "an unclosed block at the end is dropped: ${batch("Spiego bene la cosa.\n```\nnon chiuso", "it")}" }
    check(batch("Ecco il codice usato qui:\n```\nx = 1\n```\nTutto qui.", "it").let { it.size == 2 && it[1].endsWith("Tutto qui.") && it[0].startsWith("Ecco il codice usato qui:") }) { "a closed block is replaced by the language's short notice: ${batch("Ecco il codice usato qui:\n```\nx = 1\n```\nTutto qui.", "it")}" }

    // Long text without a full stop: cut at the first comma after 200 characters, then at spaces after 300.
    run {
        val head = "abcde ".repeat(35)
        val text = head + "fine, poi altro testo senza punto che continua ancora"
        val stream = SpokenSentenceStream()
        val cut = stream.update(text)
        check(cut == listOf((head + "fine,").trim())) { "$cut" }
        check(stream.update(text + " e va avanti.").isEmpty() && stream.finish() == listOf("poi altro testo senza punto che continua ancora e va avanti."))
        val noComma = "parola ".repeat(60)
        check(SpokenSentenceStream().let { it.update(noComma.trimEnd()) }.single().length in 300..330) { "no punctuation at all: cut at a space after 300 characters" }
    }

    // Reasoning and tool-call markup never reach the cutter: the caller passes the visible text (InterruptedTurn.visible); a half-written marker waits.
    run {
        val raw = "<think>ragiono qui. Punto. Altro punto.</think>Certo, controllo subito. <tool_call>{\"name\":\"clock.set\"}</tool_call>"
        val visible = InterruptedTurn.visible(raw, false)
        check(visible == "Certo, controllo subito.") { visible }
        val stream = SpokenSentenceStream("it")
        val spoken = stream.update(InterruptedTurn.visible("<think>ragiono qui. Punto.</think>Certo, controllo subito. <tool_ca", false)) + stream.update(visible) + stream.finish(visible)
        check(spoken == listOf("Certo, controllo subito.") && spoken.none { "think" in it || "tool" in it || "ragiono" in it }) { "$spoken" }
        check(InterruptedTurn.visible("<think>ancora sto ragionando. Ancora.", false).isEmpty() && SpokenSentenceStream().update("").isEmpty()) { "an open reasoning block has no visible text" }
    }

    // The model rewrote text that was already cut: nothing more is cut from the stale snapshot, and the stream never repeats a sentence.
    run {
        val stream = SpokenSentenceStream()
        check(stream.update("Prima frase di prova completa. Seconda") == listOf("Prima frase di prova completa."))
        check(stream.update("Tutta un'altra risposta del modello. Seconda").isEmpty() && stream.diverged)
        check(stream.finish("Tutta un'altra risposta del modello. Seconda frase.").isEmpty())
    }

    // Italian preparation: numbers are read as words and do not split a sentence; the same text grows to the same result.
    same("Il numero 3.14 non finisce la frase. Costa 12,50 euro, ecc. ma va bene così.", batch("Il numero 3.14 non finisce la frase. Costa 12,50 euro, ecc. ma va bene così.", "it"), "it")
    check(batch("Il numero 3.14 non finisce la frase. Costa 12,50 euro, ecc. ma va bene così.", "it").size == 2) { "${batch("Il numero 3.14 non finisce la frase. Costa 12,50 euro, ecc. ma va bene così.", "it")}" }
    check(batch("Costa 12,50 euro e basta così.", "it").single().contains("dodici euro e cinquanta")) { batch("Costa 12,50 euro e basta così.", "it").toString() }

    // Parity with the web cutter (web/speech-sentences.js): the same fixtures, whole and grown, give the same sentences (tools/speech_sentences_checks.mjs runs them too).
    val fixtures = ModelJson.parse(java.io.File("tools/speech-sentence-fixtures.json").readText()).asJsonArray
    for (fixture in fixtures) {
        val text = fixture.asJsonObject.get("text").asString
        val expected = fixture.asJsonObject.getAsJsonArray("sentences").map { it.asString }
        check(batch(text) == expected) { "${fixture.asJsonObject.get("name").asString}: ${batch(text)} != $expected" }
        for (step in listOf(1, 2, 3, 7, 25)) check(grown(text, step) == expected) { "${fixture.asJsonObject.get("name").asString} step $step: ${grown(text, step)} != $expected" }
    }

    // A shorter snapshot (a half-written marker cut away, no text between two turns) is ignored, never a rewrite; the stream keeps cutting afterwards.
    run {
        val stream = SpokenSentenceStream()
        check(stream.update("Prima frase di prova completa. Seconda") == listOf("Prima frase di prova completa."))
        check(stream.update("").isEmpty() && stream.update("Prima").isEmpty() && !stream.diverged)
        check(stream.update("Prima frase di prova completa. Seconda frase che continua dopo. Terza") == listOf("Seconda frase che continua dopo."))
        check(stream.finish("Prima frase di prova completa. Seconda frase che continua dopo. Terza") == listOf("Terza") && !stream.diverged)
    }

    // Nothing to say: empty, markup only.
    check(batch("") .isEmpty() && batch("---\n\n| a | b |\n|---|---|", "it").isEmpty())
    println("SpokenSentenceStreamChecks OK")
}
