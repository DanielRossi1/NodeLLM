package nodellm.gateway

import nodellm.core.*
import java.util.concurrent.atomic.AtomicInteger

/** Regression (determinism audit F05): a tool decision and a tool listing read the clock once, so the request and the verdict share one time. */
fun main() {
    val identity = Identity("fixture", "fixture", Role.USER, Scopes.user)
    val executor = object : ToolExecutor {
        override fun definitions(): List<ToolDefinition> = emptyList()
        override fun execute(tool: String, arguments: Map<String, String>, cancelled: () -> Boolean): ToolExecution = error("not executed")
    }
    val reads = AtomicInteger()
    ToolBroker(ToolPolicy(), executor, { true }, clock = { 1_000L + reads.incrementAndGet() }).use { broker ->
        reads.set(0)
        broker.decision(identity, UserQuestion.NAME)
        check(reads.get() == 1) { "decision must read the clock once, read ${reads.get()} times" }
        reads.set(0)
        broker.definitions(identity)
        check(reads.get() == 1) { "listing must read the clock once, read ${reads.get()} times" }
    }
    println("Tool broker clock checks passed: one clock reading per decision and per listing")
}
