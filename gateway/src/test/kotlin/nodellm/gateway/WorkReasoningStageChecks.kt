package nodellm.gateway

import nodellm.core.*

/** The reasoning stage of each Work step follows the run's tool history; chat and the first step keep the effort cap. */
fun main() {
    val identity = Identity("master", "native", Role.MASTER, Scopes.user)
    val tool = ModelTool("project.read_file", "Read a file.", "path", "File path.")
    val request = GenerationRequest(listOf(ChatMessage("user", "x")), null, GenerationParameters(4096))
    fun work() = ConversationRun(identity, request, listOf(tool), 24, 5000, project = "p", outputBudget = 65_536)
    fun stageOf(run: ConversationRun) = ConversationParameters.prepare(run, run.stepTokens(null)).reasoningStage

    val first = work()
    check(stageOf(first) == ReasoningStage.FIRST) { "first step of a Work run keeps the effort cap" }
    val chat = ConversationRun(identity, request, listOf(tool), 8, 5000)
    check(stageOf(chat) == ReasoningStage.FIRST) { "chat is never a follow-up" }

    val afterResult = work().apply { calls = 1 }
    check(stageOf(afterResult) == ReasoningStage.AFTER_RESULT) { "step after a successful tool result" }

    val afterFailure = work().apply { calls = 1; lastFailure = "project.read_file" to 1 }
    check(stageOf(afterFailure) == ReasoningStage.AFTER_FAILURE) { "step after a failed tool call" }
    val afterRefusal = work().apply { calls = 1; argumentCorrections = 1 }
    check(stageOf(afterRefusal) == ReasoningStage.AFTER_FAILURE) { "step after a refused call" }

    val correction = work().apply { calls = 1; responseCorrections = 1 }
    check(stageOf(correction) == ReasoningStage.FIRST) { "a format correction is a first step" }

    // The cap reaches the generation: low effort on a follow-up step is 256, a first step keeps its own cap.
    val low = ConversationRun(identity, GenerationRequest(listOf(ChatMessage("user", "x")), null, GenerationParameters(4096, thinkingEffort = "low")), listOf(tool), 24, 5000, project = "p", outputBudget = 65_536)
    low.calls = 1
    val lowParameters = ConversationParameters.prepare(low, low.stepTokens(null))
    check(ReasoningBudget.tokens(lowParameters.thinkingEffort, lowParameters.maximumTokens, stage = lowParameters.reasoningStage) == 256) { "low follow-up stays low" }
    println("Work reasoning stage checks passed: first, after result, after failure, format correction")
}
