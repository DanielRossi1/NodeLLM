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
    println("Deliberation depth checks passed: every effort scales thinking to greetings and simple replies")
}
