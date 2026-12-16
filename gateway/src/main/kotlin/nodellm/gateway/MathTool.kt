package nodellm.gateway

import nodellm.core.Identity
import nodellm.core.ModelTool

/**
 * The arithmetic tool every default chat offers: one expression, evaluated by [Calculator] (a bounded BigDecimal parser, no code).
 * It reads and writes nothing, so it is read-only and the master policy allows it without a prompt. Each call still goes through
 * the broker, which records the run like any other tool.
 */
object MathTool : NodeTool {
    const val NAME = "math.calc"
    /** Longer expressions are refused before parsing; [Calculator] has its own, larger limits for the built-in server. */
    const val MAX_EXPRESSION = 200
    override val definition = ToolDefinition(NAME, "Calculator", true, "Evaluates one arithmetic expression; read-only, no side effects")
    override val schema = ModelTool(NAME,
        "Exact arithmetic on numbers: + - * / % ^, parentheses, sqrt, abs, min, max, round. Use it for any arithmetic; do not compute by hand. Not for text, dates or units.",
        "expression", "One arithmetic expression, at most 200 characters, for example (17*23)+4 or sqrt(2).")
    override val readOnly = true
    /** Malformed input is refused at submit, so the model receives the reason at once and can correct the expression. */
    override fun validate(arguments: Map<String, String>) { Calculator.evaluate(expression(arguments)) }
    override fun execute(identity: Identity, arguments: Map<String, String>, cancelled: () -> Boolean): ToolExecution =
        ToolExecution(Calculator.evaluate(expression(arguments)))

    private fun expression(arguments: Map<String, String>): String {
        require(arguments.keys == setOf("expression")) { "math.calc takes only expression" }
        val text = arguments.getValue("expression")
        require(text.length <= MAX_EXPRESSION) { "expression is longer than $MAX_EXPRESSION characters" }
        return text
    }
}
