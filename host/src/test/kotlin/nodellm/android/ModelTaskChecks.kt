package nodellm.android

/** A model task always ends: a thrown Error (native loader, OutOfMemoryError) is a failure, never a task stuck in LOADING. */
fun main() {
    val task = ModelTask()
    check(task.begin("LOADING", "Loading…", "m1"))
    val logged = mutableListOf<Throwable>()
    task.complete({ "ok" }, { logged += it }) { throw AssertionError("native loader fault") }
    check(task.state == "FAILED" && task.message == "native loader fault" && logged.single() is AssertionError) { "Error ends the task: ${task.view()}" }
    check(task.begin("LOADING", "again", null)) { "a finished task accepts the next operation" }
    task.complete({ "ok" }) { throw OutOfMemoryError() }
    check(task.state == "FAILED" && task.message == "Model operation failed.") { "blank message gets the generic text: ${task.view()}" }
    check(task.begin("IMPORTING", "import", null))
    task.complete({ "Model imported" }) { }
    check(task.state == "READY" && task.message == "Model imported") { "success: ${task.view()}" }
    // A failing success text or log callback never leaves the task running.
    check(task.begin("LOADING", "x", null)); task.complete({ error("notice") }, { error("log") }) { }
    check(task.state == "READY") { "success callback failure: ${task.view()}" }
    check(task.begin("LOADING", "x", null)); task.complete({ "" }, { error("log") }) { throw IllegalStateException("boom") }
    check(task.state == "FAILED" && task.message == "boom") { "log callback failure: ${task.view()}" }
    println("Model task checks passed: Error and OutOfMemoryError finish the task as failed, success and callback faults never leave it running")
}
