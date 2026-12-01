package nodellm.android

import nodellm.core.*
import nodellm.gateway.*

/** Full real model -> permitted Python tool -> model, retained=false to leave no chat fixture. */
object PythonConversationSmoke {
    fun check(node: NodeRuntime): Map<String,Any> {
        check(node.backend.models.any { it.tools }) { "Load un modello con protocollo strumenti verificato" }
        val request=GenerationRequest(listOf(ChatMessage("user","Usa lo strumento Python per eseguire print(237*19). Poi rispondi con il risultato.")),null,
            GenerationParameters(maximumTokens=384,temperature=0.0,thinkingEffort="low",rollingContext=true))
        val admitted=node.conversations.submit(node.master,request,listOf("python.execute"),retained=false)
        val id=admitted["id"] as String;val approvals=mutableSetOf<String>()
        try {
            val deadline=System.nanoTime()+180_000_000_000L
            while(true) {
                val run=node.conversations.result(node.master,id) as Map<*,*>
                if(run["state"]=="WAITING_APPROVAL") {
                    val tool=run["activeTool"] as String
                    if(approvals.add(tool)) {
                        val details=node.toolBroker.result(node.master,tool)!!
                        check(details["tool"]=="python.execute")
                        node.toolBroker.approve(node.master,Channel.NATIVE,tool,true)
                    }
                }
                if(run["state"] in setOf("COMPLETED","FAILED","CANCELLED","INTERRUPTED")) {
                    check(run["state"]=="COMPLETED") { "Python model run: ${run["error"]}" }
                    val events=run["events"] as List<*>
                    val executed=events.map { it as Map<*,*> }.filter { it["type"]=="tool_end" }.map { it["data"] as Map<*,*> }
                    check(executed.any { it["tool"]=="python.execute" && (it["result"] as ToolExecution).let { result -> !result.failed && "4503" in result.output && result.metadata["runtime"]=="MicroPython 1.29.0" } })
                    check(run["output"].toString().contains("4503"))
                    return mapOf("realModelToolCall" to true,"pythonSandboxResult" to "4503","modelUsedResult" to true,
                        "approvalOnce" to approvals.size,"steps" to run["steps"]!!,"completionTokens" to run["completionTokens"]!!,"productionHistoryUntouched" to true)
                }
                check(System.nanoTime()<deadline) { "Python model run timeout" };Thread.sleep(100)
            }
        } finally { node.conversations.cancel(node.master,id) }
    }
}
