package nodellm.gateway

/** Regression (17 October, phone): a file read by the model showed `totale = 0`; tool results now keep code characters literal. */
fun main() {
    val code = "totale = 0\nif a < b && c > d: print('ok')"
    ConversationFixture().use { fixture ->
        fixture.execution = { _, _ -> ToolExecution(code) }
        val run = fixture.terminal(fixture.submit(tokens = 256))
        check(run["state"].asString == "COMPLETED") { run.toString() }
        val result = fixture.turns.last().first.last()
        check(result.role == "tool" && "totale = 0" in result.content && "a < b && c > d" in result.content && "print('ok')" in result.content &&
            "\\u003d" !in result.content && "\\u0027" !in result.content) { result.content }
    }
    val paged = ToolText.slice(code, 0, mapOf("path" to "a.py"))
    check("totale = 0" in paged && "\\u003c" !in paged) { paged }
    check(ArgumentCorrection.invalid(nodellm.core.ToolCall("1", "code.run", emptyMap()), "x <= y").contains("x <= y"))
    // Regression: user.ask with "choices": "[]" was refused as "Failed requirement." — the model could not fix it.
    val reason = runCatching { UserQuestion.validate(mapOf("question" to "Funziona?", "choices" to "[]")) }.exceptionOrNull()?.message ?: ""
    check("exactly 3" in reason) { reason }
    println("Model JSON checks passed: tool results, paged reads and corrections keep = < > & ' literal for the model")
}
