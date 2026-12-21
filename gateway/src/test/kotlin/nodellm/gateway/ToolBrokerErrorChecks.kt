package nodellm.gateway

import nodellm.core.*

private val caller = Identity("error-owner", "error-client", Role.USER, Scopes.user)
private val errorMaster = Identity("error-master", "native", Role.MASTER, setOf("inference:submit"))

private fun throwingTool(error: Throwable): NodeTool = object : NodeTool {
    override val definition = ToolDefinition("error.tool", "Error tool", true, "")
    override val schema = ModelTool("error.tool", "Fixture", "value", "Value")
    override val readOnly = true
    override fun validate(arguments: Map<String, String>) = Unit
    override fun execute(identity: Identity, arguments: Map<String, String>, cancelled: () -> Boolean): ToolExecution = throw error
}

/**
 * The run turns FAILED inside the worker, while the worker clears its scheduled mark in finally a moment later.
 * Waits up to 5 s for that bookkeeping to finish; returns false only if the run stays outstanding.
 */
private fun awaitIdle(broker: ToolBroker): Boolean {
    val deadline = System.nanoTime() + 5_000_000_000L
    while (broker.busy()) {
        if (System.nanoTime() >= deadline) return false
        Thread.sleep(20)
    }
    return true
}

private fun silentExecutor() = object : ToolExecutor {
    override fun definitions() = emptyList<ToolDefinition>()
    override fun execute(tool: String, arguments: Map<String, String>, cancelled: () -> Boolean): ToolExecution = error("Unused")
}

/**
 * Regression: a worker Error (StackOverflowError, OutOfMemoryError, NoClassDefFoundError, AssertionError) left the run RUNNING
 * until the sweep, and approve() after close() left a run QUEUED. Every such Error ends the run as FAILED with no outstanding work; the message does not leak.
 * A fatal VM error (OutOfMemoryError) is rethrown only after the run is finished.
 */
fun main() {
    // Regression: approve() after close() reached the shut-down lanes, so the run stayed QUEUED. It is refused cleanly now.
    val approvals = ToolBroker(ToolPolicy(mapOf("error.tool" to Decision.ASK)), silentExecutor(), { true },
        nodeTools = listOf(throwingTool(IllegalStateException("unused"))))
    val waiting = approvals.submit(caller, "error.tool", mapOf("value" to "x"), "policy")["id"] as String
    check(approvals.result(caller, waiting)?.get("state") == "WAITING_APPROVAL") { "the run waits for the master's approval" }
    approvals.close()
    val refusal = runCatching { approvals.approve(errorMaster, Channel.NATIVE, waiting, true) }.exceptionOrNull()
    check(refusal is IllegalStateException) { "approve after close is refused cleanly, got ${refusal?.javaClass?.simpleName}" }
    check(approvals.result(caller, waiting)?.get("state") != "QUEUED") { "no run is left QUEUED after close" }
    for (error in listOf(StackOverflowError("/data/secret-path"), OutOfMemoryError("/data/secret-path"),
        NoClassDefFoundError("/data/secret-path"), AssertionError("/data/secret-path"))) {
        ToolBroker(ToolPolicy(mapOf("error.tool" to Decision.ALLOW)), silentExecutor(), { true }, nodeTools = listOf(throwingTool(error))).use { broker ->
            val id = broker.submit(caller, "error.tool", mapOf("value" to "x"), "auto_allowed")["id"] as String
            var state: Any? = null
            val deadline = System.currentTimeMillis() + 5_000
            while (System.currentTimeMillis() < deadline) {
                state = broker.result(caller, id)?.get("state")
                if (state == "FAILED" || state == "COMPLETED" || state == "CANCELLED") break
                Thread.sleep(20)
            }
            check(state == "FAILED") { "A worker ${error::class.simpleName} must end the run as FAILED, got $state" }
            check(!(broker.result(caller, id)?.toString() ?: "").contains("secret-path")) { "The error message must not leak the exception text" }
            check(awaitIdle(broker)) { "No run may stay outstanding after ${error::class.simpleName}" }
        }
    }

    println("Tool broker error checks passed: worker Errors end the run as FAILED without leaking, a fatal OutOfMemoryError included; approve after close is refused")
}
