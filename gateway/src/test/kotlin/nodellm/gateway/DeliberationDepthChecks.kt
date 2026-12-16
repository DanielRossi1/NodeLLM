package nodellm.gateway

import nodellm.core.DeliberationGuidance

/** Regression (23 November, phone): "Ciao" produced 233-455 reasoning tokens at effort medium. Every effort now scales thinking. */
fun main() {
    val scale = "For greetings and short questions, think in one or two sentences."
    for (effort in listOf("low", "medium", "high", "auto")) {
        check(scale in DeliberationGuidance.depth(effort)) { "$effort carries the scaling rule" }
    }
    check(DeliberationGuidance.depth("medium").startsWith("Check the necessary steps, then answer or act.")) { "medium keeps its opening" }
    check(runCatching { DeliberationGuidance.depth("extreme") }.isFailure) { "unknown effort still rejected" }
    // Regression (16 December, phone): "give only the answer" at effort low made the 4B model answer 17*23 and 15% of 240 without math.calc.
    val low = DeliberationGuidance.depth("low")
    check("give only the answer" !in low) { "low effort must not forbid the tool call before the answer" }
    check("When a listed tool gives the exact result, call it before you answer." in low) { "low effort lets the tool call come before the answer" }
    println("Deliberation depth checks passed: every effort scales thinking to greetings and simple replies")
}
