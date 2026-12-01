package nodellm.gateway

import nodellm.core.FinishReason

/** Explicit expected text, API errors and runtime counters; framing must not create empty output. */
fun main(args: Array<String>) {
    val tests = listOf(
        PrefillCase("prefilled", listOf("plan", "</think>", "Answer"), "<think>\nplan</think>Answer"),
        PrefillCase("self-tagged", listOf("<think>plan</think>Answer"), "<think>plan</think>Answer", high = false),
        PrefillCase("low-disabled", listOf("Answer"), "Answer", effort = "low"),
        PrefillCase("low-capable-no-block", listOf("plan</think>Answer"), "plan</think>Answer", low = true, effort = "low"),
        PrefillCase("empty", emptyList(), ""),
        PrefillCase("stop-before-visible", listOf("STOP", "ignored"), "", stop = "STOP"),
        PrefillCase("held-unicode", listOf("è 🚀"), "<think>\nè 🚀", stop = "LONG-STOP-SEQUENCE"),
        PrefillCase("synthetic-prefix-not-stop", listOf("plan</think>Answer"), "<think>\nplan</think>Answer", stop = "<think>"),
        PrefillCase("length", listOf("unfinished"), "<think>\nunfinished", finish = FinishReason.LENGTH),
        PrefillCase("repetition", listOf("repeated"), "<think>\nrepeated", finish = FinishReason.REPETITION),
        PrefillCase("empty-fault", emptyList(), "", fail = true))
    var count = 0
    for (test in tests) for (kind in listOf("chat", "messages", "responses")) for (stream in listOf(false, true)) {
        if (kind == "responses" && test.stop != null) continue // This format does not accept client stops.
        val result = prefillReply(test, kind, stream)
        check(result.calls == 1 && result.status == if (test.fail && !stream) 502 else 200) { "${test.name}/$kind/$stream admission" }
        check(result.text == test.expected) { "${test.name}/$kind/$stream text: ${result.text}" }
        prefillUsage(result, test.fail)
        if (stream && test.fail) check(result.events.any { it["type"]?.asString == "error" || it.has("error") })
        count++
    }
    println("Prefill format checks passed: $count synthetic single/SSE cases, three formats, exact text and usage")
    if (args.singleOrNull() != "formats-only") controlledPrefillChecks()
}
