package nodellm.android

import android.content.Context
import nodellm.core.*
import nodellm.gateway.*

object SandboxSmoke {
    fun check(context: Context): Map<String, Any> {
        val client = SandboxClient(context)
        val valid = client.run("print([1,2,3].reduce((a,b)=>a+b,0)); print('caffè 🧪');")
        check(!valid.failed && valid.stdout() == "6\ncaffè 🧪\n") { "Sandbox Unicode/math: $valid" }
        check(valid.metadata["isolatedUid"] == true && valid.metadata["privateDataDenied"] == true && valid.metadata["networkPermissionDenied"] == true)
        val absent = client.run("print(typeof fetch, typeof require, typeof process, typeof std, typeof os, typeof Atomics, typeof SharedArrayBuffer);")
        check(!absent.failed && absent.stdout().trim() == List(7) { "undefined" }.joinToString(" "))
        check(client.run("throw new Error('fixture');").failed)
        val started = System.nanoTime()
        val infinite = client.run("while(true) {}")
        check(infinite.failed && (System.nanoTime() - started) / 1_000_000 < 7000)
        check(client.run("const blocks=[];while(true)blocks.push(new Uint8Array(1024*1024));").failed)
        val output = client.run("print('x'.repeat(20000));")
        check(output.failed && output.output.length < 2048)
        check(runCatching { client.run("while(true) {}", cancelled = { true }) }.isFailure)
        check(client.run("print(6 * 7);").stdout().trim() == "42")
        val actor = Identity("fixture", "fixture", Role.MASTER, setOf("inference:submit"))
        val policy = ToolPolicy(mapOf(CodeRunTool.NAME to Decision.ASK))
        ToolBroker(policy, AndroidTools(context, SearchSecret(context)), { it == actor }).use { broker ->
            val run = broker.submit(actor, CodeRunTool.NAME, mapOf("code" to "print(40 + 2)", "language" to "javascript"))
            check(run["state"] == "WAITING_APPROVAL")
            val id = run["id"] as String
            broker.approve(actor, Channel.NATIVE, id, true)
            val deadline = System.nanoTime() + 10_000_000_000L
            while (broker.result(actor, id)?.get("state") in setOf("QUEUED", "RUNNING")) {
                check(System.nanoTime() < deadline); Thread.sleep(50)
            }
            val reply = broker.result(actor, id)!!
            check(reply["state"] == "COMPLETED") { "Broker sandbox failed: $reply" }
            check((reply["result"] as ToolExecution).stdout().trim() == "42")
        }
        return mapOf("javascript" to true, "unicode" to true, "isolatedUid" to true, "privateDataDenied" to true,
            "networkPermissionDenied" to true, "hostModulesAbsent" to true, "timeoutEnforced" to true,
            "memoryLimitEnforced" to true, "outputLimitEnforced" to true, "cancelAndRecovery" to true, "brokerApprovalAndExecution" to true)
    }
}
