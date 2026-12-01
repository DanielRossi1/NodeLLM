package nodellm.gateway

import com.google.gson.JsonParser

/** Every code run states its status and both streams, also when they are empty; the saved card fields are validated. */
fun main() {
    val python = SandboxLanguages.find("python")!!
    val silent = SandboxResult.parse("OK\n", python.limits).toExecution(python)
    check(silent.output == "Status: ok (exit 0)\nstdout: (empty — nothing was printed)\nstderr:\n(empty)") { "silent run must say so: ${silent.output}" }
    check(!silent.failed && silent.metadata["exception"] == "") { "ok run has no exception: ${silent.metadata}" }

    val failed = SandboxResult.parse("ERROR\nHello\nTraceback (most recent call last):\n  File \"x\"\nNameError: name 'y' is not defined\n", python.limits).toExecution(python)
    check(failed.failed && failed.metadata["exception"] == "NameError: name 'y' is not defined") { "exception is the last stderr line: ${failed.metadata}" }
    check(failed.output.startsWith("Status: error (exit 1)\nException: NameError") && failed.output.endsWith("stdout: (empty — nothing was printed)\nstderr:\n" +
        "Hello\nTraceback (most recent call last):\n  File \"x\"\nNameError: name 'y' is not defined")) { failed.output }

    // phone run: MicroPython named the failing import only in its last line; the model must see that line.
    val missing = SandboxResult.parse("ERROR\nTraceback (most recent call last):\n  File \"<stdin>\", line 2, in <module>\nImportError: no module named 'pytest'\n", python.limits).toExecution(python)
    check(missing.output.contains("\nException: ImportError: no module named 'pytest'\n")) { missing.output }
    check(python.note.contains("pytest") && python.note.contains("every test_ function") && python.note.contains("unittest-style")) { python.note }

    // A failing test run prints one FAILED line per test before the totals; the model must see the location and values of each.
    val testLine = "FAILED test_media (tests/test_media.py:4): assert media([1, 2.5, 3]) == 2.5 -> AssertionError (left: 1, right: 2.5)"
    val testRun = SandboxResult.parse("ERROR\n$testLine\nFAILED test_b (tests/test_b.py:2): assert False -> AssertionError\n0 passed, 2 failed\n", python.limits).toExecution(python)
    check(testRun.metadata["exception"] == "$testLine | FAILED test_b (tests/test_b.py:2): assert False -> AssertionError | 0 passed, 2 failed") { "test failures are named: ${testRun.metadata}" }
    check(testRun.output.contains("Exception: $testLine")) { testRun.output }
    val longRun = SandboxResult.parse("ERROR\nFAILED test_long (tests/test_long.py:1): " + "x".repeat(600) + "\n0 passed, 1 failed\n", python.limits).toExecution(python)
    val capped = longRun.metadata["exception"] as String
    check(capped.length <= 512 && capped.startsWith("FAILED test_long (tests/test_long.py:1): xxx")) { "summary is capped: ${capped.length}" }

    val timeout = SandboxResult.timeout().toExecution(python)
    check(timeout.output.startsWith("Status: stopped: the 7-second limit was reached") && timeout.output.endsWith("stdout: (empty — nothing was printed)\nstderr:\n(empty)")) { timeout.output }

    val cut = SandboxResult.parse("OK\n" + "a".repeat(40000), python.limits).toExecution(python)
    check(cut.output.contains("Output was cut at the size limit.") && cut.metadata["truncated"] == true) { "cut output is named" }

    val inline = CodeRunReport.withSource(silent, null)
    check(inline.output.startsWith("Source: inline code\nStatus: ok") && inline.metadata["source"] == "inline code") { inline.output }
    val file = CodeRunReport.withSource(failed, "test_utils.py")
    check(file.output.startsWith("Source: file test_utils.py\n") && file.metadata["source"] == "file test_utils.py") { file.output }

    fun details(extra: String): com.google.gson.JsonObject = JsonParser.parseString(
        "{\"name\":\"code.run\",\"arguments\":{\"path\":\"a.py\"},\"state\":\"FAILED\",\"approval\":\"AUTHORIZED\"," +
            "\"startedAt\":1700000000100,\"output\":\"o\",\"stdout\":\"\",\"stderr\":\"x\",\"sources\":[]$extra}").asJsonObject
    WorkspaceToolDetails.validate(details(",\"language\":\"python\",\"source\":\"file a.py\",\"exception\":\"NameError: x\",\"exitStatus\":1,\"timedOut\":false"))
    val rejected = listOf(",\"exitStatus\":300", ",\"timedOut\":\"yes\"", ",\"language\":\"${"l".repeat(33)}\"", ",\"source\":\"${"s".repeat(1025)}\"")
    for (extra in rejected) {
        check(runCatching { WorkspaceToolDetails.validate(details(extra)) }.isFailure) { "invalid card field accepted: ${extra.take(40)}" }
    }
    println("Code run report checks passed: empty streams are explicit, exception and source are named, card fields are bounded")
}
