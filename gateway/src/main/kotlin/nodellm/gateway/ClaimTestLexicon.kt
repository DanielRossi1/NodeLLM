package nodellm.gateway

/** Test-result claims of a final answer, in present and past forms of Italian, English, Spanish, French and German. Two kinds of phrase:
 *  STRONG names a test result by itself ("tutti i test", "4/4 passed"); GENERIC is a success verb ("runs successfully", "funziona
 *  correttamente") that claims a test run only in a sentence that also names tests (MENTION), so "The server is running successfully"
 *  claims nothing. A sentence with a future or conditional form ([FUTURE]) claims no run; a negated sentence claims nothing
 *  (see [ConversationClaims]). */
internal object ClaimTestLexicon {
    private val STRONG = listOf(
        "tutti i (?:\\d+ )?test|test superat[oi]|tests? (?:tutti )?superati|" +
            "test (?:\\p{L}+ )?(?:passano|passa|superano|supera|sono passati|è passato|sono superati|è superato)|" +
            "\\d+\\s*(?:/|su|of)\\s*\\d+ (?:tests? )?(?:passed|pass|passati|superati|passano)|\\d+ (?:tests? )?(?:passati|superati|passano)",
        "all (?:\\d+ )?tests?|tests? (?:all )?(?:are |is |now |are now )*(?:passing|passed|pass|passes|succeed|succeeds|succeeded)|" +
            "\\d+\\s*(?:/|su|of)\\s*\\d+ (?:tests? )?(?:passed|pass)|\\d+ (?:tests? )?(?:passed|passing|pass)",
        "todos los tests? (?:pasan|pasaron)|(?:los )?tests? pasan",
        "tous les tests? (?:passent|réussissent|sont réussis)|tests? (?:passent|réussi\\p{L}*)",
        "alle Tests? (?:bestehen|laufen durch)|Tests? (?:bestehen|bestanden)")
    private val GENERIC = listOf(
        "esegu(?:e|ono|ito|it[oa]|iti|ite) con successo|(?:passa|passano|passato|passati|superat[oi]|funziona|funzionano) con successo|" +
            "funzion(?:a|ano) correttamente|senza errori",
        "(?:run|runs|ran|running|execute|executes|executed|pass|passes|passed|succeed|succeeds|succeeded|work|works|worked) " +
            "(?:successfully|without errors|correctly)|without errors",
        "(?:ejecut\\p{L}*|pasan|pasaron|funciona\\p{L}*) (?:con éxito|correctamente)",
        "(?:exécut\\p{L}*|passent|réussi\\p{L}*|fonctionne\\p{L}*) (?:avec succès|correctement|sans erreur)",
        "(?:erfolgreich (?:ausgeführt|durchgelaufen)|läuft erfolgreich|laufen erfolgreich)")
    private val STRONG_RE = pattern(STRONG)
    private val GENERIC_RE = pattern(GENERIC)
    /** Words that name tests or a test suite; they turn a generic success phrase into a test claim. */
    private val MENTION = Regex("(?iu)(?<!\\p{L})(?:pytest|unittest|tests?|suites?|prova|prove|asserzion\\p{L}*|assertions?|pruebas?|essais?|" +
        "Testf[äa]lle)(?!\\p{L})")

    /** A sentence with one of these claims a test result that is not yet true: no claim is made. */
    val FUTURE = Regex("(?iu)(?<!\\p{L})(?:will|would|should|shall|could|might|if|dovrebbe|dovrebbero|potrebbe|potrebbero|sar[àa]|saranno|" +
        "passer[àa]|passeranno|eseguir[òo]|eseguiranno|se|devrait|devraient|pourra|pourront|devront|deber[íi]a|deber[íi]an|sollte|sollten|" +
        "würde|würden)(?!\\p{L})")

    /** True when [sentence] claims a passed test run: a strong phrase, or a success phrase in a sentence that names tests. */
    fun claimsPassed(sentence: String): Boolean = STRONG_RE.containsMatchIn(sentence) || (GENERIC_RE.containsMatchIn(sentence) && MENTION.containsMatchIn(sentence))

    private fun pattern(parts: List<String>) = Regex("(?iu)(?<!\\p{L})(?:${parts.joinToString("|")})(?!\\p{L})")
}
