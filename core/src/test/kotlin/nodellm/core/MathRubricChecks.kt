package nodellm.core

/** Host check: the compute rule names math.calc only when this turn offers it; without it the rule stays tool-agnostic. */
fun main() {
    val generic = "Compute: when a code tool is offered, call it for exact arithmetic, counting or dates."
    val named = "Compute: when math.calc is offered, call it for arithmetic."
    val defaultChat = setOf("skills.read", "user.ask", "math.calc")
    val withMath = NodeInstructions.harness(defaultChat, skillsListed = false, canAsk = true)
    check(withMath.contains("$named Answer directly: greetings")) { "a default chat names math.calc in the compute rule" }
    check(!withMath.contains(generic) && !withMath.contains("Compute: call calc")) { "no generic compute sentence when math.calc is offered" }
    val withoutMath = NodeInstructions.harness(setOf("skills.read", "user.ask"), skillsListed = false, canAsk = true)
    check(withoutMath.contains(generic) && !withoutMath.contains("math.calc")) { "without math.calc the rule is tool-agnostic and names no calculator" }
    check(!NodeInstructions.harness(emptySet(), skillsListed = false, canAsk = false).contains("math.calc")) { "tools off: no calculator named" }
    check(NodeInstructions.HARNESS.contains("Compute: when math.calc is offered, call it for arithmetic, and a code tool for counting or dates. Answer directly:")) { "the default harness names math.calc" }
    check(NodeInstructions.HARNESS.split("Compute:").size == 2) { "the compute rule is still defined once" }
    check(PrefixSignature.CHAT_TOOLS == setOf("skills.read", "user.ask", "math.calc")) { "the chat kind is the default set with math.calc" }
    check(PrefixSignature.kindOf(defaultChat.map { ModelTool(it, "Tool $it.", "argument", "Argument.") }) == PrefixSignature.CHAT) { "the default set is the chat kind" }
    check(PrefixSignature.kindOf(listOf("skills.read", "user.ask").map { ModelTool(it, "Tool $it.", "argument", "Argument.") }) != PrefixSignature.CHAT) { "without math.calc the set is another kind" }
    println("Math rubric checks passed: the compute rule names math.calc only when offered, and the default chat set is the chat kind")
}
