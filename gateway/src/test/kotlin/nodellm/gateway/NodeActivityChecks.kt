package nodellm.gateway

import nodellm.core.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private fun waitIdle(condition: () -> Boolean) {
    val end=System.nanoTime()+5_000_000_000L
    while(!condition()) { check(System.nanoTime()<end);Thread.sleep(2) }
}
fun main() {
    val actor=Identity("activity-owner","fixture",Role.USER,Scopes.user)
    val master=Identity("master","native",Role.MASTER,Scopes.user)
    val entered=CountDownLatch(1);val release=CountDownLatch(1)
    val executor=object:ToolExecutor {
        override fun definitions()=listOf(ToolDefinition("code.run","Fixture",true,""))
        override fun execute(tool:String,arguments:Map<String,String>,cancelled:()->Boolean):ToolExecution {
            entered.countDown();check(release.await(5,TimeUnit.SECONDS));return ToolExecution("late")
        }
    }
    ToolBroker(ToolPolicy(mapOf("code.run" to Decision.ALLOW,UserQuestion.NAME to Decision.ALLOW)),executor,{true}).use { tools ->
        val gate=NodeActivity({false},{false},tools::busy)
        check(!gate.snapshot().getValue("busy"))
        val question=tools.submit(actor,UserQuestion.NAME,mapOf("question" to "Choose", "choices" to "[\"One\",\"Two\",\"Three\"]"))
        check(question["state"]=="WAITING_INPUT" && tools.busy())
        check(gate.snapshot()==mapOf("busy" to true,"inference" to false,"conversations" to false,"tools" to true,"model" to false))
        check(runCatching { gate.requireIdle() }.exceptionOrNull() is NodeBusy)
        tools.cancel(actor,question["id"]as String);check(!tools.busy())
        val running=tools.submit(actor,"code.run",mapOf("language" to "javascript","code" to "hold"));check(entered.await(5,TimeUnit.SECONDS))
        tools.cancel(actor,running["id"]as String);check(tools.busy())
        // Cancelled queued tasks still occupy bounded executor work until their actual callbacks run.
        repeat(3) { val queued=tools.submit(actor,"code.run",mapOf("language" to "javascript","code" to "queued"));tools.cancel(actor,queued["id"]as String) }
        check(runCatching { tools.submit(actor,"code.run",mapOf("language" to "javascript","code" to "flood")) }.exceptionOrNull() is QueueFull)
        val native=tools.submit(master,UserQuestion.NAME,mapOf("question" to "Master", "choices" to "[\"A\",\"B\",\"C\"]"))
        tools.cancel(master,native["id"]as String)
        check(runCatching { gate.requireIdle() }.exceptionOrNull() is NodeBusy)
        release.countDown();waitIdle { !tools.busy() };gate.requireIdle()
    }
    ToolBroker(ToolPolicy(mapOf("code.run" to Decision.ASK)),executor,{true}).use { tools ->
        val approval=tools.submit(actor,"code.run",mapOf("language" to "javascript","code" to "not executed"));check(approval["state"]=="WAITING_APPROVAL")
        check(tools.busy());tools.cancel(actor,approval["id"]as String);check(!tools.busy())
    }
    ConversationFixture(Decision.ASK).use { fixture ->
        val id=fixture.submit()
        awaitConversationCheck { fixture.result(id)?.get("state")?.asString=="WAITING_APPROVAL" && fixture.jobs.idle() }
        val gate=NodeActivity({!fixture.jobs.idle()},fixture.conversations::busy,fixture.broker::busy)
        check(gate.snapshot().getValue("conversations") && gate.snapshot().getValue("tools"))
        check(runCatching { gate.requireIdle() }.exceptionOrNull() is NodeBusy)
        fixture.conversations.cancel(fixture.first,id);waitIdle { !gate.snapshot().getValue("busy") }
    }
    ConversationFixture().use { fixture ->
        fixture.policy.configure(fixture.master,Channel.NATIVE,UserQuestion.NAME,Decision.ALLOW)
        fixture.answer={_,_-> "<function name=\"user.ask\"><param name=\"question\">Choose</param><param name=\"choices\">[A,B,C]</param></function>" }
        val id=fixture.conversations.submit(fixture.first,GenerationRequest(listOf(ChatMessage("user","Ask")),"fixture",
            GenerationParameters(64,0.0)),listOf(UserQuestion.NAME))["id"]as String
        awaitConversationCheck { fixture.result(id)?.get("state")?.asString=="WAITING_USER" && fixture.jobs.idle() }
        val gate=NodeActivity({!fixture.jobs.idle()},fixture.conversations::busy,fixture.broker::busy)
        check(gate.snapshot().getValue("conversations") && gate.snapshot().getValue("tools"))
        check(runCatching { gate.requireIdle() }.exceptionOrNull() is NodeBusy)
        fixture.conversations.cancel(fixture.first,id);waitIdle { !gate.snapshot().getValue("busy") }
    }
    val model=NodeActivity({false},{false},{false},{true})
    check(runCatching { model.requireIdle() }.exceptionOrNull() is NodeBusy)
    model.requireIdle(insideModelTask=true)
    check(NodeActivity({false},{false},{false}).snapshot().keys==setOf("busy","inference","conversations","tools","model"))
    println("Global activity passed: input/approval waits, cancelled worker drain, bounded cancel flood, master eligibility, orchestration and model observations without owner payloads")
}
