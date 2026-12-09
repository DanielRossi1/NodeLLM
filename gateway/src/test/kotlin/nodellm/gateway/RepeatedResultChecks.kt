package nodellm.gateway

/** Repeated identical results: labelled from the second occurrence, tools closed after the second labelled one; changing results untouched. */
fun main() {
    // The same result three times: the first is plain, the next two are labelled, and only the third closes the tools.
    val repeated = observe("web.search", listOf("same", "same", "same"))
    check(repeated[0] == Pair("same", false)) { "first occurrence changed: ${repeated[0]}" }
    check(repeated[1].first.startsWith("same\n\n[web.search returned exactly this 2 times; it will not change.") && !repeated[1].second) { "second: ${repeated[1]}" }
    check(repeated[2].first.endsWith("returned exactly this 3 times; it will not change. Continue from what you have and finish the task.]") && repeated[2].second) { "third: ${repeated[2]}" }

    // Results that keep changing are never labelled and never close the tools, however many there are.
    val changing = observe("web.fetch", listOf("page 1", "page 2", "page 3", "page 4", "page 5"))
    check(changing.all { it.first.startsWith("page ") && it.first.length == 6 && !it.second }) { "changing result labelled or closed: $changing" }

    // A repeat that comes back after a different result is counted from the first occurrence of its text, as the run records it.
    val mixed = observe("web.search", listOf("a", "b", "a"))
    check(mixed[2].first == "a\n\n[web.search returned exactly this 2 times; it will not change. Continue from what you have and finish the task.]" && !mixed[2].second) { "mixed: ${mixed[2]}" }
    println("RepeatedResultChecks passed")
}

/** Runs the labelling as ConversationToolStep does: the occurrence count per result text, then the label and the close rule. */
private fun observe(tool: String, results: List<String>): List<Pair<String, Boolean>> {
    val counts = mutableMapOf<String, Int>()
    return results.map { text ->
        val occurrence = (counts[text] ?: 0) + 1
        counts[text] = occurrence
        RepeatedResults.annotate(tool, text, occurrence) to RepeatedResults.closes(occurrence)
    }
}
