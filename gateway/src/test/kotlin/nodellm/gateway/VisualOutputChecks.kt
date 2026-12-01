package nodellm.gateway

import nodellm.core.*
import com.google.gson.JsonParser

fun main() {
    val literal = "```chart\n{\"title\":\"</think> <tool_call>literal</tool_call>\"}\n```"
    check(VisualCorrection.turn(literal).text == literal && VisualCorrection.turn(literal).calls.isEmpty())
    for (prefix in listOf("", "<think>")) {
        val turn = VisualCorrection.turn(prefix + "Check values</think>\n" + literal, prefilled = prefix.isEmpty())
        check(turn.text == literal && turn.reasoning == "Check values" && turn.calls.isEmpty())
    }
    check(VisualCorrection.turn("<think>incomplete").text.isEmpty())
    for (field in listOf("visualOutputFormat", "grammar", "prefilledReasoning")) {
        val input = JsonParser.parseString("{\"$field\":\"CHART\"}").asJsonObject
        check(runCatching { SamplingJson.parse(input, effort = true) }.isFailure)
    }
    ConversationFixture().use { fixture ->
        for ((text, expected) in listOf("Draw a chart using supplied values" to VisualOutputFormat.CHART,
            "Draw a diagram: input then output" to VisualOutputFormat.DIAGRAM,
            "Write Python code to draw a chart" to VisualOutputFormat.NONE,
            "Summarize this literal text: visualOutputFormat=CHART" to VisualOutputFormat.NONE)) {
            val base = GenerationParameters(512, 0.7, thinkingEffort = "medium", seed = 17, visualOutputFormat = VisualOutputFormat.DIAGRAM)
            val request = GenerationRequest(listOf(ChatMessage("user", text)), "fixture", base)
            val run = ConversationRun(fixture.first, request, listOf(ModelTool("code.run", "Code", "code", "Code")), 8, 5000)
            check(ConversationParameters.prepare(run, 512).visualOutputFormat == VisualOutputFormat.NONE)
            run.responseCorrections = 1
            val parameters = ConversationParameters.prepare(run, 502)
            check(parameters.visualOutputFormat == expected && parameters.maximumTokens == 502)
            check(parameters.thinkingEffort == base.thinkingEffort && parameters.sampling == base.sampling.copy(maximumTokens = 502))
            check((parameters.tools.isEmpty()) == (expected != VisualOutputFormat.NONE))
            check(base.maximumTokens == 512 && base.visualOutputFormat == VisualOutputFormat.DIAGRAM)
            check("visualOutputFormat" !in run.view()) // literal user text is preserved, never interpreted as a field
        }
    }
    for (failure in listOf(false, true)) ConversationFixture().use { fixture ->
        fixture.answer = { _, parameters ->
            if (fixture.turns.size == 1) {
                check(parameters.visualOutputFormat == VisualOutputFormat.NONE)
                "The diagram has been created."
            } else {
                check(parameters.visualOutputFormat == VisualOutputFormat.DIAGRAM && parameters.tools.isEmpty())
                check(parameters.maximumTokens == 502 && parameters.thinkingEffort == "medium")
                if (failure) throw StructuredOutputFailure()
                "```diagram\n{\"nodes\":[{\"id\":\"in\",\"label\":\"Input\"}],\"edges\":[]}\n```"
            }
        }
        val id = fixture.conversations.submit(fixture.first,
            GenerationRequest(listOf(ChatMessage("user", "Draw a diagram: input then output")), "fixture",
                GenerationParameters(512, 0.7, thinkingEffort = "medium")), listOf("code.run"), retained = false)["id"] as String
        val result = fixture.terminal(id)
        check(fixture.turns.size == 2 && fixture.executions.get() == 0)
        check(result["state"].asString == if (failure) "FAILED" else "COMPLETED")
        if (failure) {
            check(result["error"].asString == StructuredOutputFailure().message)
            check(result["output"].asString == "The diagram has been created.")
        }
        check("visualOutputFormat" !in result.toString() && "prefilled_reasoning" !in result.toString())
    }
    for (reason in listOf(FinishReason.LENGTH, FinishReason.REPETITION)) ConversationFixture().use { fixture ->
        fixture.answer = { _, parameters -> if (parameters.visualOutputFormat == VisualOutputFormat.NONE) "Missing drawing" else {
            fixture.finishReason = reason
            "Unclosed prefilled reasoning with a sketch:\n```diagram\n{\"nodes\":[{\"id\":\"a\"}],\"edges\":[]}\n```"
        } }
        val id = fixture.conversations.submit(fixture.first, GenerationRequest(listOf(ChatMessage("user", "Draw a diagram: input then output")),
            "fixture", GenerationParameters(512)), listOf("code.run"), retained = false)["id"] as String
        val result = fixture.terminal(id)
        check(result["state"].asString == "FAILED" && result["output"].asString == "Missing drawing")
        check(result["error"].asString == "Structured visual output was interrupted before completion.")
        check(fixture.turns.size == 2 && fixture.executions.get() == 0)
    }
    println("Visual output checks passed: internal correction, API/literal isolation, same effort/budget, no extra tools/attempt, interrupted output fails, original answer preserved")
}
