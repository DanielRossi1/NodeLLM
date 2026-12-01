package nodellm.gateway

/** The debug line of a run names the entry and at most 20 project paths, and never shows contents. */
fun main() {
    val one = SandboxModules.frame("tests/test_somma.py", mapOf("utils.py" to "SECRET_BODY = 1\n"))
    check(SandboxFrameLog.describe("python", one) == "Sandbox run: language=python entry=tests/test_somma.py modules=1 names=[utils.py]") {
        SandboxFrameLog.describe("python", one) }
    check("SECRET" !in SandboxFrameLog.describe("python", one)) { "contents never logged" }
    val many = SandboxModules.frame("main.py", (0 until 25).associate { "m$it.py" to "x" })
    val line = SandboxFrameLog.describe("python", many)
    check(line.endsWith("modules=25 names=[" + (0 until 25).map { "m$it.py" }.sorted().take(20).joinToString(",") + ",...]")) { line }
    check(SandboxFrameLog.describe("javascript", "") == "Sandbox run: language=javascript entry=none modules=0 names=[]")
    check(SandboxFrameLog.describe("lua", "9 2\nabc") == "Sandbox run: language=lua frame=unreadable") { SandboxFrameLog.describe("lua", "9 2\nabc") }
    println("Sandbox frame log checks passed: entry and at most 20 names, contents never included, malformed frames named")
}
