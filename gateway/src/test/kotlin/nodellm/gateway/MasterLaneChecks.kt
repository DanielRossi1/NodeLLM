package nodellm.gateway

import nodellm.core.*
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Shared tool/conversation lanes: clients can never fill or overtake the phone master. */
fun main() {
    val scopes = setOf("inference:submit", "jobs:read", "jobs:cancel")
    val phone = Identity("master", "native-master", Role.MASTER, scopes)
    val keys = KeyRegistry()
    val clients = (1..5).map { keys.authenticate(keys.issue(phone, Channel.NATIVE, "client$it", scopes).secret)!! }
    val gate = CountDownLatch(1)
    val order = CopyOnWriteArrayList<String>()
    val broker = ToolBroker(ToolPolicy(mapOf("code.run" to Decision.ALLOW)), object : ToolExecutor {
        override fun definitions() = listOf(ToolDefinition("code.run", "JS", true, ""))
        override fun execute(tool: String, arguments: Map<String, String>, cancelled: () -> Boolean): ToolExecution {
            check(gate.await(5, TimeUnit.SECONDS)); order += arguments.getValue("code"); return ToolExecution("ok")
        }
    }, { it == phone || keys.active(it) })
    broker.use {
        val blocker = broker.submit(clients[0], "code.run", mapOf("language" to "javascript","code" to "blocker"))["id"] as String
        awaitConversationCheck { broker.result(clients[0], blocker)?.get("state") == "RUNNING" }
        for (index in 1..3) clients.drop(1).forEach { client -> broker.submit(client, "code.run", mapOf("language" to "javascript","code" to "client")) }
        // 13 client runs are active; clients can still reach the shared cap of 16.
        clients.drop(1).take(3).forEach { client -> broker.submit(client, "code.run", mapOf("language" to "javascript","code" to "client")) }
        check(runCatching { broker.submit(clients[4], "code.run", mapOf("language" to "javascript","code" to "x")) }.exceptionOrNull() is QueueFull)
        val first = broker.submit(phone, "code.run", mapOf("language" to "javascript","code" to "master-1"))["id"] as String
        val second = broker.submit(phone, "code.run", mapOf("language" to "javascript","code" to "master-2"))["id"] as String
        gate.countDown()
        awaitConversationCheck { broker.result(phone, second)?.get("state") == "COMPLETED" && broker.result(phone, first)?.get("state") == "COMPLETED" }
        check(order.take(3) == listOf("blocker", "master-1", "master-2")) { "Tool order $order" }
    }
    println("Master lane checks passed: tool lane master-first FIFO beyond the client cap, running client not preempted")
}
