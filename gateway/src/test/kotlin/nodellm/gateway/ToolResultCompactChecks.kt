package nodellm.gateway

import com.google.gson.JsonObject
import com.google.gson.JsonParser

/** Results are compact when they are created: the model's copy drops echoed content, the UI record keeps the full output. */
fun main() {
    val python = SandboxLanguages.find("python")!!
    // Project write: the diff and the old hash stay in the full output; the model gets the outcome and the new hash.
    val saved = JsonObject().apply {
        addProperty("path", "notes.md"); addProperty("version", 3L); addProperty("bytes", 5L)
        addProperty("beforeSha", "a".repeat(64)); addProperty("afterSha", "b".repeat(64)); addProperty("diff", "+four\n-three")
    }
    val write = ProjectOutput.saved("Saved notes.md (5 bytes, version 3) in the project files.", saved)
    val modelWrite = JsonParser.parseString(write.forModel()).asJsonObject
    check(modelWrite.get("afterSha").asString == "b".repeat(64) && modelWrite.get("version").asLong == 3L && modelWrite.get("path").asString == "notes.md") { write.forModel() }
    check(!modelWrite.has("diff") && !modelWrite.has("beforeSha") && "+four" !in write.forModel()) { "no echoed diff for the model: ${write.forModel()}" }
    check("+four" in write.output && !write.failed) { "the UI record keeps the diff: ${write.output}" }
    check(write.forModel().length < write.output.length) { "the compact result is shorter" }

    // Code run: status, exception and both stream ends reach the model; a long stream keeps its head and tail, bounded.
    val long = SandboxResult.parse("OK\nSTART-" + "x".repeat(3000) + "-END", python.limits).toExecution(python)
    check(long.forModel().length <= ToolText.MODEL_CHARACTERS && "Status: ok (exit 0)" in long.forModel()) { "status first" }
    check(long.forModel().contains("START-") && long.forModel().contains("-END") && "middle omitted" in long.forModel()) { "head and tail kept" }
    check(long.output.contains("x".repeat(3000))) { "the UI record keeps the full stream" }
    val failed = SandboxResult.parse("ERROR\nTraceback (most recent call last):\n  File \"t.py\", line 2\nFAILED test_b (t.py:2): assert False -> AssertionError\nAssertionError: boom\n", python.limits).toExecution(python)
    check(failed.failed && "Exception: " in failed.forModel() && "FAILED test_b" in failed.forModel() && "AssertionError: boom" in failed.forModel()) { failed.forModel() }
    // The source prefix applies to the model copy too.
    val sourced = CodeRunReport.withSource(failed, "t.py")
    check(sourced.forModel().startsWith("Source: file t.py\nStatus:")) { sourced.forModel().take(80) }
    // Without a compact copy the model reads the full output, cut as before.
    val plain = ToolExecution("a".repeat(5000))
    check(plain.forModel() == ToolText.headAndTail("a".repeat(5000)) && plain.forModel().length == ToolText.MODEL_CHARACTERS) { "fallback" }
    println("Tool result compact checks passed: writes keep the hash without the diff, code runs keep status, exception and both stream ends, the full output stays in the UI record")
}
