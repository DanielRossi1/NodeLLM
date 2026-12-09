package nodellm.gateway

import nodellm.core.*

/** Argument healing (synonym for the single required argument) and typed coercion before the schema judges a call. */
fun main() {
    val search = ModelToolCatalog.schemas.getValue("web.search")
    val fetch = ModelToolCatalog.schemas.getValue("web.fetch")
    val ask = UserQuestion.schema
    val csv = CsvTool.schema
    fun call(name: String, arguments: Map<String, String>) = ToolCall("c1", name, arguments)

    // One unknown synonym and no canonical key: the value moves to the canonical key, and the schema then accepts it.
    val healedSearch = ArgumentRepair.repair(listOf(search), call("web.search", mapOf("q" to "cats"))).arguments
    check(healedSearch == mapOf("query" to "cats") && search.accepts(healedSearch)) { "search: $healedSearch" }
    val healedFetch = ArgumentRepair.repair(listOf(fetch), call("web.fetch", mapOf("uri" to "https://example.com/"))).arguments
    check(healedFetch == mapOf("url" to "https://example.com/") && fetch.accepts(healedFetch)) { "fetch: $healedFetch" }

    // The canonical key and an alias together are never guessed: the call stays as the model wrote it and is refused.
    val both = mapOf("query" to "a", "q" to "b")
    check(ArgumentRepair.repair(listOf(search), call("web.search", both)).arguments == both && !search.accepts(both)) { "both keys healed" }
    // Two unknown keys, or a synonym this tool does not list, are not guesses either.
    val two = mapOf("q" to "a", "extra" to "b")
    check(ArgumentRepair.repair(listOf(search), call("web.search", two)).arguments == two) { "two unknown keys healed" }
    val unlisted = mapOf("zzz" to "a")
    check(ArgumentRepair.repair(listOf(search), call("web.search", unlisted)).arguments == unlisted) { "unlisted key healed" }
    // A tool with two required arguments is never healed, even with a single unknown key.
    val askAlias = mapOf("q" to "Which?", "choices" to "[\"Yes\",\"No\",\"Not sure\"]")
    check(ArgumentRepair.repair(listOf(ask), call("user.ask", askAlias)).arguments == askAlias) { "two-required tool healed" }

    // The healing is recorded by field names only: the value never reaches the diagnostic line.
    val lines = mutableListOf<String>()
    val previous = ToolCallDiagnostics.sink
    ToolCallDiagnostics.sink = { lines += it }
    try { ArgumentRepair.repair(listOf(search), call("web.search", mapOf("q" to "secret-value-42"))) } finally { ToolCallDiagnostics.sink = previous }
    check(lines.size == 1 && "field=q -> query" in lines.single() && "secret-value-42" !in lines.single()) { "diagnostic: $lines" }

    // Typed values: a numeric string and a sign are read as the canonical integer; a value that is not a number stays and is refused.
    val offset = ArgumentRepair.repair(listOf(fetch), call("web.fetch", mapOf("url" to "https://example.com/", "offset" to "+5"))).arguments
    check(offset["offset"] == "5" && fetch.accepts(offset)) { "offset: $offset" }
    val badOffset = ArgumentRepair.repair(listOf(fetch), call("web.fetch", mapOf("url" to "https://example.com/", "offset" to "NaN"))).arguments
    check(badOffset["offset"] == "NaN" && !fetch.accepts(badOffset)) { "NaN offset accepted" }

    // A list written as JSON is canonicalised; a bare word is not turned into a list.
    val choices = ArgumentRepair.repair(listOf(ask), call("user.ask", mapOf("question" to "Pick", "choices" to " [ \"a<b\", \"c\", \"d\" ] "))).arguments
    check(ask.accepts(choices)) { "canonical list refused: $choices" }
    check(choices["choices"] == "[\"a<b\",\"c\",\"d\"]") { "list not canonical: ${choices["choices"]}" }
    val bare = ArgumentRepair.repair(listOf(ask), call("user.ask", mapOf("question" to "Pick", "choices" to "yes"))).arguments
    check(!ask.accepts(bare)) { "bare word accepted as list" }

    // The delimiter is a choice: the tab character is a value and survives the repair untouched.
    val tab = ArgumentRepair.repair(listOf(csv), call("data.csv", mapOf("text" to "a\tb", "delimiter" to "\t"))).arguments
    check(csv.accepts(tab) && tab["delimiter"] == "\t") { "tab delimiter: $tab" }
    // A spelled-out name is not a guess at the symbol: it stays as written and is refused.
    val named = ArgumentRepair.repair(listOf(csv), call("data.csv", mapOf("text" to "a;b", "delimiter" to "Semicolon"))).arguments
    check(named["delimiter"] == "Semicolon" && !csv.accepts(named)) { "named delimiter: $named" }

    // Text is never rewritten: spaces and case in a query stay exactly as written.
    val text = ArgumentRepair.repair(listOf(search), call("web.search", mapOf("query" to "  Mixed Case  "))).arguments
    check(text == mapOf("query" to "  Mixed Case  ")) { "text changed: $text" }
    // Regression (check run 3): a list written as plain words has every key present but a value of the wrong type. It gets the normal
    // correction naming the value; it must not fail the run.
    val plainList = call("user.ask", mapOf("question" to "Format?", "choices" to "Text, Table, JSON"))
    val correction = ArgumentCorrection.message(ask, plainList)
    check("does not match its type" in correction && "choices" in correction) { "mistyped value not corrected: $correction" }
    println("ArgumentRepairChecks passed")
}
