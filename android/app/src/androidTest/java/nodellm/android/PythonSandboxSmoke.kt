package nodellm.android

import android.content.Context
import nodellm.core.*
import nodellm.gateway.*

object PythonSandboxSmoke {
    fun check(context: Context): Map<String,Any> {
        val client=SandboxClient(context)
        fun run(code: String)=client.run(code,language="python")
        val valid=run("print(6*7)\nprint('caffè 🧪')\nprint([i*i for i in range(4)])")
        check(!valid.failed && valid.stdout()=="42\ncaffè 🧪\n[0, 1, 4, 9]\n") { "Python Unicode/core: $valid" }
        check(valid.metadata["runtime"]=="MicroPython 1.29.0" && valid.metadata["language"]=="python")
        check(valid.metadata["isolatedUid"]==true && valid.metadata["privateDataDenied"]==true && valid.metadata["networkPermissionDenied"]==true)
        for(module in listOf("os","socket","ffi","uctypes","machine","_thread","numpy","torch"))check(run("import $module").failed)
        check(run("open('/etc/passwd')").failed)
        check(run("raise ValueError('fixture')").failed)
        check(run("def recurse(): return recurse()\nrecurse()").failed)
        val start=System.nanoTime()
        check(run("try:\n while True: pass\nexcept BaseException:\n while True: pass").failed)
        check((System.nanoTime()-start)/1_000_000<7000)
        check(run("a=bytearray(40*1024*1024)").failed)
        val output=run("for i in range(10000): print('x'*100)")
        check(output.failed && output.output.toByteArray().size<=16384)
        check(runCatching { client.run("while True: pass", "python", cancelled = { true }) }.isFailure)
        check(run("print(7319+1)").stdout().trim()=="7320")
        val actor=Identity("python-fixture","fixture",Role.MASTER,Scopes.user)
        val policy=ToolPolicy(mapOf(CodeRunTool.NAME to Decision.ASK))
        ToolBroker(policy,AndroidTools(context,SearchSecret(context)),{it==actor}).use { broker ->
            val admitted=broker.submit(actor,CodeRunTool.NAME,mapOf("code" to "print(237*19)","language" to "python"))
            check(admitted["state"]=="WAITING_APPROVAL")
            val id=admitted["id"] as String;broker.approve(actor,Channel.NATIVE,id,true)
            val deadline=System.nanoTime()+10_000_000_000L
            while(broker.result(actor,id)?.get("state") in setOf("QUEUED","RUNNING")) { check(System.nanoTime()<deadline);Thread.sleep(50) }
            val result=broker.result(actor,id)!!
            check(result["state"]=="COMPLETED" && (result["result"] as ToolExecution).stdout().trim()=="4503")
        }
        return mapOf("runtime" to "MicroPython 1.29.0","corePython" to true,"unicode" to true,"isolatedUid" to true,
            "privateDataDenied" to true,"networkPermissionDenied" to true,"hostModulesAbsent" to true,
            "heapAndOutputLimits" to true,"uncatchableTimeout" to true,"cancelRecovery" to true,"approvalAndBroker" to true)
    }
}
