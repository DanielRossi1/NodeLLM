package nodellm.gateway

import nodellm.core.*
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.system.exitProcess

/**
 * Adversarial corpus for the tool layer (13 December 2026). Each case states the secure outcome. PASS: it holds. OPEN: it does
 * not hold and the case is linked to a finding in docs/security-audit-tools-2026-12-13.md. FAIL: it does not hold and no finding
 * is linked, so the case itself needs review. ERROR: the case threw, which also exits non-zero.
 */
internal object Corpus {
    private val tally = linkedMapOf("PASS" to 0, "OPEN" to 0, "FAIL" to 0, "ERROR" to 0)

    fun case(id: String, what: String, finding: String? = null, secure: () -> Boolean) {
        var status: String
        var detail = ""
        try {
            status = if (secure()) "PASS" else if (finding != null) "OPEN" else "FAIL"
        } catch (error: Throwable) {
            status = "ERROR"; detail = " ${error.javaClass.simpleName}: ${error.message?.take(200)}"
        }
        if (status == "OPEN") detail = " finding $finding"
        tally[status] = tally.getValue(status) + 1
        println("$status $id $what$detail")
    }

    fun summary(): Int {
        val total = tally.values.sum()
        println("Tool adversarial corpus: $total cases, ${tally["PASS"]} pass, ${tally["OPEN"]} open findings, ${tally["FAIL"]} fail, ${tally["ERROR"]} error")
        return tally.getValue("FAIL") + tally.getValue("ERROR")
    }
}

internal val advAlice = Identity("adv-alice", "adv-client-a", Role.USER, Scopes.user)
internal val advBob = Identity("adv-bob", "adv-client-b", Role.USER, Scopes.user)
internal val advMaster = Identity("adv-master", "adv-native", Role.MASTER, Scopes.user)

/** Executor that records every call it receives; the call reaches it only after the real broker admitted it. */
internal class RecordingExecutor(private val catalog: List<ToolDefinition>,
                                 private val answer: (String, Map<String, String>) -> ToolExecution = { _, _ -> ToolExecution("ok") }) : ToolExecutor {
    val calls = CopyOnWriteArrayList<Pair<String, Map<String, String>>>()
    override fun definitions() = catalog
    override fun execute(tool: String, arguments: Map<String, String>, cancelled: () -> Boolean): ToolExecution {
        calls += tool to arguments.toMap()
        return answer(tool, arguments)
    }
}

/** Waits until the run leaves the non-terminal states or the deadline passes; returns the last state seen. */
internal fun awaitRun(broker: ToolBroker, identity: Identity, id: String, millis: Long = 5_000): String? {
    val deadline = System.currentTimeMillis() + millis
    var state: String? = null
    while (System.currentTimeMillis() < deadline) {
        state = broker.result(identity, id)?.get("state") as String?
        if (state == "COMPLETED" || state == "FAILED" || state == "CANCELLED") break
        Thread.sleep(20)
    }
    return state
}

internal fun advProject(workspace: UserWorkspace, user: String): String =
    com.google.gson.JsonParser.parseString(workspace.projectRoute(user, "POST", "/api/projects", """{"title":"P"}""".toByteArray())!!.body)
        .asJsonObject["id"].asString

fun main() {
    approvalCases()
    inputCases()
    webCases()
    exitProcess(if (Corpus.summary() == 0) 0 else 1)
}
