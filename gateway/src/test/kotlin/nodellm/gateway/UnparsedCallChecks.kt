package nodellm.gateway

/** Call markup left as text (including zero-width copies) is detected; code fences and plain answers are not. */
fun main() {
    val zwsp = "​"
    check(UnparsedCall.mentions("Chiamo <${zwsp}function name=\"project.read_file\"><param name=\"path\">a</param></function>"))
    check(UnparsedCall.mentions("<function name=\"code.run\">"))
    check(UnparsedCall.mentions("<tool_call>\n<function=x>"))
    check(!UnparsedCall.mentions("Use this syntax:\n```xml\n<function name=\"x\"></function>\n```\nDone."))
    check(!UnparsedCall.mentions("Il risultato è 42, nessuno strumento necessario."))
    check(!UnparsedCall.mentions("Functions are useful; <functional> is a different tag."))
    // Driver regression: a text answer that still contains call markup must be a malformed call, never a COMPLETED answer.
    check(ConversationPresentation.UNPARSED_MESSAGE.contains("nothing was executed"))
    println("Unparsed call checks passed: broken call markup is detected outside code fences")
}
