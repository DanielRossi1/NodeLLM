package nodellm.gateway

/** Native protocol parsing, output bounds on character boundaries, timeouts and the model-facing result text. */
fun main() {
    val limits = SandboxLanguages.find("python")!!.limits
    val python = SandboxLanguages.find("python")!!
    val ok = SandboxResult.parse("OK\nhello\n", limits)
    check(ok.stdout == "hello\n" && ok.stderr.isEmpty() && ok.exitStatus == 0 && !ok.timedOut) { ok.toString() }
    val error = SandboxResult.parse("ERROR\nNameError: x", limits)
    check(error.stderr == "NameError: x" && error.stdout.isEmpty() && error.exitStatus == 1) { error.toString() }
    val split = SandboxResult.parse("ERROR\nout line\u001EValueError", limits)
    check(split.stdout == "out line" && split.stderr == "ValueError" && split.exitStatus == 1) { split.toString() }
    check(SandboxResult.parse("garbage", limits).exitStatus == 1 && SandboxResult.parse("garbage", limits).stderr.contains("invalid")) { "invalid status" }
    val long = SandboxResult.parse("OK\n" + "è".repeat(9000), limits)
    check(long.truncated && long.stdout.toByteArray().size <= limits.outputBytes && long.stdout.all { it == 'è' }) { "multi-byte cut stays valid" }
    val timeout = SandboxResult.timeout().toExecution(python)
    check(timeout.failed && timeout.output.contains("7-second limit") && timeout.metadata["timedOut"] == true) { timeout.toString() }
    // Regression (21 December, phone): a Python run stopped by its own deadline reported timedOut=false in the metadata.
    for ((language, text) in listOf("python" to "Python time limit exceeded", "lua" to "Lua time limit exceeded", "javascript" to "JavaScript time limit exceeded",
        "sql" to "Error at line 1: execution time limit exceeded (2000 ms)\n  WITH RECURSIVE c(x) AS (SELECT 1 UNION ALL SELECT x FROM c) SELECT count(*) FROM c;")) {
        val found = SandboxLanguages.find(language)!!
        val stopped = SandboxResult.parse("ERROR\nprinted\u001E$text\n", found.limits)
        check(stopped.timedOut && stopped.exitStatus == 1 && stopped.toExecution(found).metadata["timedOut"] == true) { "$language: $stopped" }
        check(!SandboxResult.parse("OK\n$text\n", found.limits).timedOut) { "$language: an OK run is never a timeout" }
    }
    check(!SandboxResult.parse("ERROR\nValueError: no time limit exceeded here\n", limits).timedOut) { "only the runtime's own line counts" }
    val both = SandboxResult.parse("OK\nprinted\u001Ewarn", limits).toExecution(python)
    check(both.output == "Status: ok (exit 0)\nstdout:\nprinted\nstderr:\nwarn" && both.metadata["stdout"] == "printed" && both.metadata["stderr"] == "warn" && !both.failed) { both.output }
    val plain = SandboxResult.parse("OK\n4503\n", limits).toExecution(python)
    check(plain.output == "Status: ok (exit 0)\nstdout:\n4503\nstderr:\n(empty)" && plain.metadata["runtime"] == "MicroPython 1.29.0" && plain.metadata["language"] == "python") { plain.output }
    println("Sandbox result checks passed: protocol, stdout and stderr separation, bounds and timeouts")
}
