package nodellm.gateway

import nodellm.core.ModelTool
import nodellm.core.NodeInstructions

/** After one user.ask in a run, the question tool is no longer offered for the rest of that run: no serial questions. */
fun main() {
    val skills = ModelTool("skills.read", "Read a skill.", "name", "Skill name.")
    val schemas = listOf(skills, UserQuestion.schema)
    check(UserQuestion.offeredAfter(schemas, questionsAsked = 0) == schemas) { "user.ask is offered before any question" }
    check(UserQuestion.offeredAfter(schemas, questionsAsked = 1) == listOf(skills)) { "user.ask is dropped after the first question" }
    check(UserQuestion.offeredAfter(listOf(UserQuestion.schema), questionsAsked = 2) .isEmpty()) { "a later question never brings it back" }
    // After one answered question the system text and the follow-up context must not both permit another question.
    val offeredNow = UserQuestion.offeredAfter(schemas, questionsAsked = 1).map { it.name }.toSet()
    val systemAfterAnswer = NodeInstructions.harness(offeredNow, skillsListed = false, canAsk = "user.ask" in offeredNow, questionAsked = true)
    check(UserQuestion.INPUT_CONTEXT.contains("Do not ask another clarification") && !systemAfterAnswer.contains("ask the focused question in your reply")) {
        "after one question, the system text and the follow-up never both permit a question"
    }
    // The card always offers three suggestions (and free text): fewer are topped up, more are cut, duplicates and blanks never count.
    fun choicesOf(json: String): List<String> = UserQuestion.choices(ArgumentRepair.repair(schemas, nodellm.core.ToolCall("c", UserQuestion.NAME, mapOf("question" to "Which?", "choices" to json))).arguments)
    check(choicesOf("[\"A\",\"B\",\"C\"]") == listOf("A", "B", "C")) { "three choices stay as given" }
    check(choicesOf("[\"A\"]") == listOf("A") + UserQuestion.FILLERS.take(2)) { "one choice is topped up to three" }
    check(choicesOf("[]").size == 3 && choicesOf("[\" \",\"A\",\"A\"]").let { it.size == 3 && it.first() == "A" }) { "none, blank or duplicate choices are topped up" }
    check(choicesOf("[\"A\",\"B\",\"C\",\"D\",\"E\"]") == listOf("A", "B", "C")) { "more than three keep the first three" }
    check(choicesOf("[\"Use a sensible default\"]").let { it.size == 3 && it.distinct().size == 3 }) { "a filler already given is not repeated" }
    val notArray = mapOf("question" to "Which?", "choices" to "yes or no")
    check(ArgumentRepair.repair(schemas, nodellm.core.ToolCall("c", UserQuestion.NAME, notArray)).arguments == notArray && runCatching { UserQuestion.validate(notArray) }.isFailure) { "a non-array stays refused" }
    println("User question offer checks passed: user.ask leaves the offered tools after one question in a run")
}
