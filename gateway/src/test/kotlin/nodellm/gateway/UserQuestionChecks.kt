package nodellm.gateway

import nodellm.core.*

fun main() {
    val owner=Identity("owner","client",Role.USER,Scopes.user);val foreign=owner.copy(userId="other",clientId="other")
    var now=0L;val policy=ToolPolicy(mapOf(UserQuestion.NAME to Decision.ALLOW))
    val executor=object: ToolExecutor {
        override fun definitions()=emptyList<ToolDefinition>()
        override fun execute(tool: String,arguments: Map<String,String>,cancelled: ()->Boolean): ToolExecution=error("No executor may run a user question")
    }
    val arguments=mapOf("question" to "Which output format?","choices" to "[\"Markdown\",\"CSV\",\"JSON\"]")
    ToolBroker(policy,executor,{true},clock={now}).use { broker ->
        val run=broker.submit(owner,UserQuestion.NAME,arguments,"ask");val id=run["id"] as String
        check(run["state"]=="WAITING_INPUT")
        check(broker.answer(foreign,id,"CSV")==null && broker.result(foreign,id)==null)
        val answer=broker.answer(owner,id,"Use a custom plain text report")!!
        check(answer["state"]=="COMPLETED" && (answer["result"] as ToolExecution).output=="Use a custom plain text report")
        check(runCatching { broker.answer(owner,id,"Again") }.isFailure)
        check(policy.rules(owner.copy(role=Role.MASTER),Channel.NATIVE)[UserQuestion.NAME]==Decision.ALLOW)
        val relaxed=broker.submit(owner,UserQuestion.NAME,arguments+("choices" to "[Red, Green, Blue]"))
        check(relaxed["questionChoices"]==listOf("Red","Green","Blue"));broker.cancel(owner,relaxed["id"] as String)
        policy.configure(owner.copy(role=Role.MASTER),Channel.NATIVE,UserQuestion.NAME,Decision.ASK)
        val consent=broker.submit(owner,UserQuestion.NAME,arguments)
        check(consent["state"]=="WAITING_APPROVAL")
        check(broker.approve(owner.copy(role=Role.MASTER),Channel.NATIVE,consent["id"] as String,true)["state"]=="WAITING_INPUT")
        broker.answer(owner,consent["id"] as String,"CSV")
        policy.configure(owner.copy(role=Role.MASTER),Channel.NATIVE,UserQuestion.NAME,Decision.ALLOW)
        val waiting=broker.submit(owner,UserQuestion.NAME,arguments)["id"] as String
        now=ToolApprovalWindow.DEFAULT_MILLIS+1;check(broker.result(owner,waiting)!!["state"]=="CANCELLED")
        check(runCatching { broker.answer(owner,waiting,"Late") }.isFailure)
        now=0;val cancelled=broker.submit(owner,UserQuestion.NAME,arguments)["id"] as String
        check(broker.cancel(owner,cancelled));check(runCatching { broker.answer(owner,cancelled,"No") }.isFailure)
        for(choices in listOf("[]","[\"one\",\"two\"]","[\"a\",\"a\",\"b\"]","[true,1,null]"))check(runCatching { broker.submit(owner,UserQuestion.NAME,arguments+("choices" to choices)) }.isFailure)
    }
    println("User questions passed: three suggestions, free text, explicit answer, owner isolation, no executor/permissions, one-shot and expiry/cancel")
}
