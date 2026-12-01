package nodellm.gateway

import nodellm.core.GenerationParameters
import nodellm.core.ModelTool

/** The execution rule is offered with the code tool only, and names the languages that are available now. */
fun main() {
    val code = ModelTool("code.run", "Code.", "language", "Language id.", listOf("code" to "Source code."))
    val legacy = ModelTool("python.execute", "Python.", "code", "Python source code.")
    val search = ModelTool("web.search", "Web.", "query", "Search words.")
    fun rule(vararg tools: ModelTool) = ToolCallInstructions.apply(GenerationParameters(tools = tools.toList())).skillContext
    check(ToolCallInstructions.execution() in rule(code) && "call code.run first" in rule(code)) { "code.run carries the rule" }
    check(ToolCallInstructions.execution() in rule(legacy)) { "an earlier name carries the rule too" }
    check(ToolCallInstructions.execution() !in rule(search) && ToolCallInstructions.execution() !in ToolCallInstructions.apply(GenerationParameters()).skillContext) { "no code tool, no rule" }
    check("(available: javascript, python, lua, sql)" in rule(code)) { "rule lists the available languages" }
    println("Execution rule checks passed: the rule follows the code tool and lists the available languages")
}
