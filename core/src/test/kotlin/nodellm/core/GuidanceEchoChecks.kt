package nodellm.core

import java.time.ZonedDateTime

/** Regression (24 November, phone): MiniCPM5 echoed "Effort medium..." as a stray first line before "17 volte 23 fa 391.". */
fun main() {
    val now = ZonedDateTime.parse("2026-11-24T09:05:00+01:00[Europe/Rome]")
    // Per-turn guidance carries no labels, headings or bracket tags the model could copy.
    val labels = listOf("effort", "medium", "reasoning budget", "[", "]")
    for (effort in listOf("low", "medium", "high", "auto")) for (code in listOf(false, true)) {
        val tail = TurnTail.render(now, effort, "", code).lowercase()
        for (label in labels) check(label !in tail) { "per-turn guidance contains '$label': $tail" }
    }
    check(!DeliberationGuidance.depth("medium").contains("Effort")) { "no effort label in depth text" }
    // Exact or near-exact echoes of a guidance line are removed when they open or close the answer.
    val language = TurnTail.LANGUAGE
    check(GuidanceEcho.strip("Check the necessary steps, then answer or act.\n\n17 volte 23 fa 391.") == "17 volte 23 fa 391.") { "leading guidance echo" }
    check(GuidanceEcho.strip("17 volte 23 fa 391.\n${language.uppercase().replace(".", "")}") == "17 volte 23 fa 391.") { "trailing echo, case and punctuation ignored" }
    check(GuidanceEcho.strip("Ecco.\nstop comparing once the next action is clear\n") == "Ecco.") { "long partial echo at the end" }
    // Everything else is kept untouched.
    check(GuidanceEcho.strip("Sì.\nCiao") == "Sì.\nCiao") { "short words are never partial echoes" }
    check(GuidanceEcho.strip("Risposta.\nThink briefly, then give only the answer.\nFine.") == "Risposta.\nThink briefly, then give only the answer.\nFine.") { "middle lines are kept" }
    check(GuidanceEcho.strip("Think briefly, then give only the answer.") == "Think briefly, then give only the answer.") { "a single-line answer is never changed" }
    check(GuidanceEcho.strip("Il tramonto è alle 17.\nSeconda riga.") == "Il tramonto è alle 17.\nSeconda riga.") { "ordinary answers are unchanged" }
    check(GuidanceEcho.strip("Risposta.\n\n") == "Risposta.\n\n") { "blank lines do not create an echo" }
    println("Guidance echo checks passed: no labels in per-turn guidance, leading or trailing echoes removed, ordinary answers kept")
}
