package nodellm.gateway

/** Regression (23 November, phone): Python sent to code.run ended in a bare SyntaxError and then a tool loop.
 *  A SyntaxError from the wrong language now names the right one; other failures and sources stay unchanged. */
fun main() {
    val javascript = SandboxLanguages.find("javascript")!!
    val python = SandboxLanguages.find("python")!!
    val both = setOf("javascript", "python")
    val syntax = ToolExecution("SyntaxError: invalid syntax", failed = true)
    val source = "import datetime\nprint(datetime.date(2026, 12, 25))"
    val hinted = LanguageHint.annotate(javascript, source, syntax, both)
    check(hinted.failed && hinted.output.startsWith("SyntaxError: invalid syntax") && hinted.output.endsWith("Use code.run with language \"python\" for Python.")) { hinted.output }
    check(LanguageHint.annotate(javascript, source, syntax, setOf("javascript")).output.endsWith("Rewrite in JavaScript.")) { "no other language ready" }
    check(LanguageHint.annotate(python, "const x = 2n ** 61n - 1n;\nconsole.log(x)", syntax, both).output.endsWith("language \"javascript\" for JavaScript.")) { "JavaScript sent to Python" }
    check(LanguageHint.annotate(python, "let y = 1", syntax, setOf("python")).output.endsWith("Rewrite in Python.")) { "JavaScript without the other language" }
    check(LanguageHint.annotate(python, "print(1)", syntax, both) == syntax) { "Python source is not a JavaScript error" }
    check(LanguageHint.annotate(javascript, "print(6 * 7)", syntax, both) == syntax) { "JavaScript source gets no hint" }
    check(LanguageHint.annotate(javascript, source, ToolExecution("ReferenceError: datetime is not defined", failed = true), both).output.indexOf("python") < 0) { "other errors unchanged" }
    check(LanguageHint.annotate(javascript, source, ToolExecution("SyntaxError: ok", failed = false), both).output == "SyntaxError: ok") { "successful runs unchanged" }
    println("Language hint checks passed: SyntaxError from the wrong language names the right one")
}
