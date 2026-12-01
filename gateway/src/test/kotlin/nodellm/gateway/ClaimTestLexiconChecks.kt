package nodellm.gateway

import nodellm.core.*

/** Test-result claims in present and past forms of several languages; future, conditional and negated sentences claim nothing. */
fun main() {
    val claimed = listOf("Il test esegue con successo (5 pass).", "I test passano.", "Il test passa con successo.", "All tests pass.",
        "The suite runs successfully.", "Die Tests laufen erfolgreich durch.", "Los tests pasan con éxito.", "Les tests passent.",
        "Alle Tests bestehen.", "Tutti i 5 test passati.", "Now all tests are passing.",
        "All tests run without errors.", "Il test passa correttamente.")
    for (sentence in claimed) check(claimsTests(sentence)) { "claim not recognised: $sentence" }
    val unclaimed = listOf("Il test non passa.", "I test non passano ancora.", "Il test passerà domani.", "The tests should pass.",
        "If the tests pass, we are done.", "Esegui i test e dimmi se passano.", "I test falliscono.", "Ecco la spiegazione.",
        "The server is running successfully.", "Il server esegue con successo la richiesta.", "The server runs without errors.",
        "Il file è stato letto senza errori.")
    for (sentence in unclaimed) check(!claimsTests(sentence)) { "unexpected claim: $sentence" }
    check(ClaimLexicon.claims("Il test esegue con successo (5 pass).").single { it.kind == WorkKind.TESTS }.count == 5) { "pass count" }

    // A run that passes three tests does not support a claim of five, whatever the language of the answer.
    val counted = newRun()
    done(counted, CodeRunTool.NAME, output = "3 passed, 0 failed")
    check(review(counted, "Ciao", "Il test esegue con successo (5 pass).").problem == ConversationFinalGate.Problem.RUN_NOT_VERIFIED) { "5 pass against 3" }
    check(review(counted, "Ciao", "Il test esegue con successo (3 pass).").problem == ConversationFinalGate.Problem.NONE) { "3 pass matches" }
    check(review(newRun(), "Ciao", "Il test esegue con successo.").problem == ConversationFinalGate.Problem.RUN_NOT_VERIFIED) { "no run at all" }
    println("Test claim lexicon checks passed: present and past forms in IT, EN, ES, FR, DE; future, conditional and negated sentences")
}

private fun claimsTests(sentence: String): Boolean = ClaimLexicon.claims(sentence).any { it.kind == WorkKind.TESTS }
