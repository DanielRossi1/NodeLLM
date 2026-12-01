package nodellm.gateway

/** the phone's debug log must show that a result came back before the isolated service is unbound. */
fun main() {
    val limits = SandboxLimits(timeoutMs = 2000, externalTimeoutMs = 7000, memoryBytes = 16L * 1024 * 1024, outputBytes = 16384, sourceBytes = 32768)
    val failed = SandboxResult.parse("ERROR\nImportError: no module named 'importlib'", limits)
    val line = SandboxResultLog.describe("python", failed)
    check(line == "Sandbox result: language=python exit=1 bytes=stdout:0,stderr:40 timedOut=false truncated=false") { line }
    val ok = SandboxResult.parse("OK\nTRUE\u001E", limits)
    check(SandboxResultLog.describe("python", ok) == "Sandbox result: language=python exit=0 bytes=stdout:4,stderr:0 timedOut=false truncated=false") { SandboxResultLog.describe("python", ok) }
    val accented = SandboxResult.parse("OK\nòè€\u001E", limits)
    check(SandboxResultLog.describe("javascript", accented).contains("stdout:7,")) { "UTF-8 byte count" }
    check(!SandboxResultLog.describe("python", failed).contains("importlib")) { "output text never logged" }
    check(SandboxResultLog.describe("python", SandboxResult.timeout()) == "Sandbox result: language=python exit=1 bytes=stdout:0,stderr:0 timedOut=true truncated=false")
    println("Sandbox result log checks passed: exit, byte counts and flags per run, never the output text")
}
