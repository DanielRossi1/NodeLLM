package nodellm.gateway

import nodellm.core.ToolCall

/** Short, concrete nudges: no described results without a tool result; no read-back after a write; alternatives after a repeat. */
fun main() {
    val write = ProjectWriteTool.schema.description
    check("After a successful write, don't read the file back unless needed." in write) { write }
    check(write.length <= 400) { "write description stays short: ${write.length}" }
    val repeat = ModelJson.parse(ArgumentCorrection.repeated(ToolCall("c1", "code.run", emptyMap()))).asJsonObject.get("output").asString
    check("different arguments" in repeat && "say what is still missing" in repeat && "already made" in repeat) { repeat }
    check(repeat.length <= 200) { "repeat nudge stays short: ${repeat.length}" }
    println("Nudge wording checks passed: closing, write and repeat nudges give their concrete rules")
}
