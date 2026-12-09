package nodellm.core

/** Typed tool arguments: canonical coercion, refusal of values that are not the type, and schema acceptance of typed values. */
fun main() {
    val integer = ArgumentType.Integer(0, 9_999_999)
    check(integer.coerce("+3") == "3" && integer.coerce(" 42 ") == "42" && integer.coerce("007") == "7") { "integer spellings" }
    for (bad in listOf("3.5", "NaN", "Infinity", "1e3", "", "99999999999999999999", "-1", "10000000")) {
        check(integer.coerce(bad) == null) { "integer accepted $bad" }
    }
    check(ArgumentType.Boolean.coerce("yes") == "true" && ArgumentType.Boolean.coerce("No") == "false" && ArgumentType.Boolean.coerce("sì") == "true") { "boolean" }
    check(ArgumentType.Boolean.coerce("maybe") == null) { "boolean accepted maybe" }

    val choice = ArgumentType.Choice(listOf(",", ";", "\t"))
    check(choice.coerce("\t") == "\t" && choice.coerce(";") == ";") { "choice exact" }
    check(ArgumentType.Choice(listOf("open", "closed")).coerce(" CLOSED ") == "closed") { "choice ignores case and blanks" }
    check(choice.coerce("|") == null) { "choice accepted |" }

    check(ArgumentType.TextList.coerce("[\"a\", \"b\"]") == "[\"a\",\"b\"]") { "list canonical" }
    check(ArgumentType.TextList.coerce("[\"<&>\"]") == "[\"<&>\"]") { "list escapes HTML" }
    check(ArgumentType.TextList.coerce("[1, 2]") == null && ArgumentType.TextList.coerce("a, b") == null) { "list accepted non-strings" }
    check(ArgumentType.TextList.coerce("{\"a\":1}") == null && ArgumentType.TextList.coerce("[") == null) { "list accepted object or broken json" }

    val tool = ModelTool("demo.tool", "d", "count", "a count", listOf("mode" to "a choice"), types = mapOf(
        "count" to integer, "mode" to ArgumentType.Choice(listOf("fast", "slow"))))
    check(tool.accepts(mapOf("count" to "5", "mode" to "fast"))) { "typed values refused" }
    check(!tool.accepts(mapOf("count" to "five", "mode" to "fast"))) { "typed integer accepted" }
    check(!tool.accepts(mapOf("count" to "5", "mode" to "medium"))) { "choice outside list accepted" }
    check(ModelTool("plain.tool", "d", "text", "t").typeOf("text") == ArgumentType.Text) { "untyped default" }
    val rejected = runCatching { ModelTool("bad.tool", "d", "a", "x", types = mapOf("zzz" to ArgumentType.Boolean)) }
    check(rejected.isFailure) { "type for a missing argument accepted" }
    println("ArgumentTypeChecks passed")
}
