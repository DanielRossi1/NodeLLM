package nodellm.core

import java.text.Normalizer

/**
 * Closed lexicon of small talk in Italian, English, Spanish, French, German and Portuguese: greetings, thanks,
 * acknowledgements, farewells. A turn is covered only when every one of its words belongs to one of these phrases.
 * Matching ignores case, accents and punctuation, so "sì!", "Grazie mille" and "Tschüss" are covered.
 */
object ShortTurnLexicon {
    /** Longest turn, in words, that can be small talk. */
    const val MAX_WORDS = 4
    private const val MAX_PHRASE_WORDS = 3

    private val PHRASES = setOf(
        // Italian
        "ciao", "cia", "salve", "buongiorno", "buon giorno", "buonasera", "buona sera", "buonanotte", "buona notte", "buon pomeriggio",
        "buona giornata", "grazie", "mille", "tante", "tante grazie", "ok", "okay", "va bene", "bene", "benissimo", "perfetto",
        "perfetta", "certo", "si", "no", "d accordo", "capito", "chiaro", "esatto", "bravo", "brava", "ottimo", "ottima",
        "fantastico", "arrivederci", "a presto", "a dopo", "a tutti", "ciao ciao", "prego", "di nulla", "figurati",
        // English
        "hi", "hello", "hey", "thanks", "thank", "you", "thank you", "thx", "yes", "yeah", "yep", "nope", "no", "great", "good",
        "cool", "bye", "goodbye", "see you", "later", "alright", "all right", "sure", "perfect", "okay", "fine", "nice", "awesome",
        "good morning", "good afternoon", "good evening", "good night", "you're welcome", "welcome", "got it", "understood", "no problem",
        // Spanish
        "hola", "gracias", "muchas gracias", "vale", "adios", "buenos dias", "buenas tardes", "buenas noches", "perfecto", "bien",
        "de nada", "claro", "genial", "hasta luego", "bueno", "buenas",
        // French
        "bonjour", "bonsoir", "salut", "merci", "merci beaucoup", "oui", "non", "d accord", "parfait", "au revoir", "coucou",
        "beaucoup", "bonne journee", "bonne nuit", "super",
        // German
        "hallo", "guten morgen", "guten tag", "guten abend", "danke", "vielen dank", "ja", "nein", "gut", "prima", "tschuss",
        "auf wiedersehen", "alles klar", "in ordnung", "genau",
        // Portuguese
        "ola", "obrigado", "obrigada", "muito obrigado", "valeu", "sim", "nao", "bom dia", "boa tarde", "boa noite", "tudo bem",
        "tchau", "ate logo", "otimo", "otima",
    )

    /** Acknowledgements that say yes: after a reply that proposes an action, they mean "go ahead", so the turn is not small talk. */
    private val AFFIRMATIVE = setOf(
        "si", "yes", "yeah", "yep", "ok", "okay", "sure", "va bene", "certo", "vale", "d accordo", "bene", "perfetto", "perfect",
        "alright", "all right", "fine", "oui", "ja", "sim", "claro", "genau", "alles klar", "in ordnung", "tudo bem",
    )

    /** Words of [text] after accent folding: lowercase letters and digits only, apostrophes split words. */
    fun words(text: String): List<String> {
        val folded = Normalizer.normalize(text, Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "").lowercase()
        return folded.split(Regex("[^\\p{L}\\p{Nd}]+")).filter { it.isNotEmpty() }
    }

    /** True when the whole text is at most [MAX_WORDS] words and every word is covered by a lexicon phrase. */
    fun covers(text: String): Boolean {
        val tokens = words(text)
        if (tokens.isEmpty() || tokens.size > MAX_WORDS) return false
        val reachable = BooleanArray(tokens.size + 1).also { it[0] = true }
        for (end in 1..tokens.size) {
            for (length in 1..minOf(MAX_PHRASE_WORDS, end)) {
                if (reachable[end - length] && tokens.subList(end - length, end).joinToString(" ") in PHRASES) { reachable[end] = true; break }
            }
        }
        return reachable[tokens.size]
    }

    /** True when one of the words or phrases of [text] is an affirmative acknowledgement. */
    fun affirms(text: String): Boolean {
        val padded = " ${words(text).joinToString(" ")} "
        return AFFIRMATIVE.any { " $it " in padded }
    }
}
