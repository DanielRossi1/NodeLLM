package nodellm.gateway

import nodellm.core.*

private val caller = Identity("error-owner", "error-client", Role.USER, Scopes.user)

/** Regression: a StackOverflowError in a tool worker left the run RUNNING forever; it must end FAILED. */
fun main() {
    val node = object : NodeTool {
        override val definition = ToolDefinition("error.tool", "Error tool", true, "")
        override val schema = ModelTool("error.tool", "Fixture", "value", "Value")
        override val readOnly = true
        override fun validate(arguments: Map<String, String>) = Unit
        override fun execute(identity: Identity, arguments: Map<String, String>, cancelled: () -> Boolean): ToolExecution =
            throw StackOverflowError("/data/secret-path")
    }
    val executor = object : ToolExecutor {
        override fun definitions() = emptyList<ToolDefinition>()
        override fun execute(tool: String, arguments: Map<String, String>, cancelled: () -> Boolean): ToolExecution = error("Unused")
    }
    ToolBroker(ToolPolicy(mapOf("error.tool" to Decision.ALLOW)), executor, { true }, nodeTools = listOf(node)).use { broker ->
        val submitted = broker.submit(caller, "error.tool", mapOf("value" to "x"), "auto_allowed")
        val id = submitted["id"] as String
        var state: Any? = null
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            state = broker.result(caller, id)?.get("state")
            if (state == "FAILED" || state == "COMPLETED" || state == "CANCELLED") break
            Thread.sleep(20)
        }
        check(state == "FAILED") { "A worker Error must end the run as FAILED, got $state" }
        check(!(broker.result(caller, id)?.toString() ?: "").contains("secret-path")) { "The error message must not leak the exception text" }
        check(!broker.busy()) { "No run may stay outstanding after the failure" }
    }
    println("Tool broker error checks passed: worker StackOverflowError ends the run as FAILED without leaking its message")
}
