package nodellm.core

/** Degradation inside a long Work run, with a synthetic budget: characters count as tokens, plus 10 per message. */
private fun count(input: List<ChatMessage>) = input.sumOf { 10 + it.content.length }
private fun fit(messages: List<ChatMessage>, available: Int) = RollingContext.fit(messages, available + 40, 40, count = ::count)
private fun rejected(messages: List<ChatMessage>, available: Int) = runCatching { fit(messages, available) }.exceptionOrNull() is ContextWindowOverflow

fun main() {
    // Excerpt: head and tail stay, the omitted count is visible, surrogate pairs are not split.
    val long = ChatMessage("tool", "A".repeat(1000) + "Z".repeat(1000), "t1", "project.read_file")
    val excerpt = ToolResultExcerpt.shorten(long, 300)
    check(excerpt.content.startsWith("A") && excerpt.content.endsWith("Z") && "[… 1700 chars omitted]" in excerpt.content) { excerpt.content.take(60) }
    check(ToolResultExcerpt.shorten(long, 2000) === long && ToolResultExcerpt.shorten(long, 0).content.contains("[… 2000 chars omitted]"))
    val emoji = ToolResultExcerpt.shorten(ChatMessage("tool", "\uD83D\uDE00".repeat(50), "e", "x"), 7)
    check(Regex("[\\uD800-\\uDBFF](?![\\uDC00-\\uDFFF])|(?<![\\uD800-\\uDBFF])[\\uDC00-\\uDFFF]").find(emoji.content) == null) { "surrogate split" }

    // A. The current run alone is too large: older tool results shorten, every turn and the latest result stay whole.
    val run = listOf(ChatMessage("user", "Fix the project"), ChatMessage("assistant", "call 1"), ChatMessage("tool", "x".repeat(4000), "a", "project.read_file"),
        ChatMessage("assistant", "call 2"), ChatMessage("tool", "y".repeat(400), "b", "project.read_file"))
    val shrunk = fit(run, 1000)
    check(shrunk.messages.size == run.size && shrunk.messages.first() == run.first()) { "turns kept" }
    check(shrunk.messages.last() == run.last() && shrunk.window.removedMessages == 0 && shrunk.window.removedTurns == 0) { "latest result kept" }
    check(shrunk.window.shortenedMessages == 1 && shrunk.messages[2].content.contains("chars omitted")) { "older result shortened" }
    check(shrunk.window.promptTokensAfter <= 1000 && shrunk.window.promptTokensAfter == count(shrunk.messages)) { "exact count" }

    // B. Earlier turns go before the current run is cut past its smallest excerpt, and never the current user message.
    val history = listOf(ChatMessage("user", "old question"), ChatMessage("assistant", "o".repeat(900)),
        ChatMessage("user", "Now run it"), ChatMessage("assistant", "call"), ChatMessage("tool", "r".repeat(200), "c", "code.run"))
    val withHistory = fit(history, 300)
    check(withHistory.messages.first().content == "Now run it" && withHistory.window.removedTurns == 1 && withHistory.window.removedMessages == 2) { "earlier turn dropped" }

    // C. Older steps of the run are dropped, oldest first, when even the smallest excerpts do not fit; the latest step stays.
    val steps = listOf(ChatMessage("user", "Check all files")) + (1..6).flatMap {
        listOf(ChatMessage("assistant", "call $it ".repeat(20)), ChatMessage("tool", "result $it ".repeat(20), "s$it", "project.read_file")) } +
        listOf(ChatMessage("assistant", "final call"), ChatMessage("tool", "last", "end", "project.read_file"))
    val pruned = fit(steps, 330)
    check(pruned.messages.first().content == "Check all files" && pruned.messages.last().toolCallId == "end") { "latest step kept" }
    check(pruned.messages.none { it.toolCallId == "s1" } && pruned.window.removedMessages >= 2) { "oldest step dropped first" }
    check(pruned.messages.size < steps.size && pruned.window.promptTokensAfter <= 330)

    // D. A latest tool result larger than the window is shortened; the exchange stays.
    val huge = listOf(ChatMessage("user", "Summarise"), ChatMessage("assistant", "call"), ChatMessage("tool", "h".repeat(5000), "z", "project.read_file"))
    val latest = fit(huge, 400)
    check(latest.messages.size == 3 && latest.messages.last().toolCallId == "z" && latest.messages.last().content.contains("chars omitted")) { "latest shortened" }

    // Failure only when the latest user message (with the system part of the count) cannot fit.
    check(rejected(listOf(ChatMessage("user", "u".repeat(500))), 300)) { "user alone too large" }
    check(!rejected(listOf(ChatMessage("user", "u".repeat(100)), ChatMessage("assistant", "c"), ChatMessage("tool", "t".repeat(9000), "q", "x")), 200)) { "user fits: no failure" }
    check(rejected(listOf(ChatMessage("user", "u".repeat(150)), ChatMessage("assistant", "c"), ChatMessage("tool", "t", "q", "x")), 100)) { "user plus marker too large" }
    println("Context degradation checks passed: excerpts keep head/tail, run results shorten first, earlier turns and older steps drop only when needed, latest exchange kept")
}
