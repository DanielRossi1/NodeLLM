package nodellm.gateway
import nodellm.core.*

fun main() {
    val identity=Identity("event-owner","fixture",Role.MASTER,setOf("inference:submit","jobs:read","jobs:cancel"))
    val request=GenerationRequest(listOf(ChatMessage("user","Answer")),"fixture",GenerationParameters(512,0.0))
    fun run()=ConversationRun(identity,request,emptyList(),16,5000,maximumCalls=12)
    val results=linkedMapOf<String,Any>()
    fun record(name:String,check:()->Map<String,Any?>){results[name]=try {mapOf("passed" to true)+check()}catch(e:Exception){mapOf("passed" to false,"error" to e.toString())}}
    record("deep-research-boundaries") {
        val run=run();run.event("admitted")
        repeat(12){call->
            run.event("generation_start")
            run.event("tool_start",mapOf("runId" to "t$call"))
            for(state in listOf("QUEUED","WAITING_APPROVAL","RUNNING","COMPLETED"))run.event("tool_state",mapOf("runId" to "t$call","state" to state))
            run.event("tool_end",mapOf("runId" to "t$call"))
        }
        run.event("completed")
        check(run.events.size==64)
        val types=run.events.map {it["type"]}
        check(types.first()=="admitted"&&types.last()=="completed")
        check(types.count {it=="tool_start"}==12&&types.count {it=="tool_end"}==12)
        val seq=run.events.map {it["seq"] as Int};check(seq==seq.sorted()&&seq.distinct().size==64&&seq.last()==86)
        mapOf("retained" to 64,"requested" to 86,"toolPairs" to 12)
    }
    for(disk in listOf(false,true))record("actual-completion-persist-$disk") {
        val directory=if(disk)java.nio.file.Files.createTempDirectory(java.io.File("build/tmp").toPath(),"event-store-").toFile() else null
        try {
            val run=run();val store=ConversationStore(directory);run.event("admitted");store.admit(identity.userId,run.id,run.view(),emptySet())
            repeat(63){run.state="GENERATING";run.event("generation_start");store.save(identity.userId,run.id,run.view())}
            val failure=runCatching {ConversationCompletion.finish(run,"42","42");store.save(identity.userId,run.id,run.view())}.exceptionOrNull()
            val stored=(if(disk)ConversationStore(directory) else store).read(identity.userId,run.id)!!
            check(failure==null&&stored["state"].asString=="COMPLETED"&&stored["output"].asString=="42") {
                "memory=${run.state}, stored=${stored["state"]}, output=${stored["output"]}, failure=$failure"
            }
            check(store.read("foreign-owner",run.id)==null)
            mapOf("memory" to run.state,"stored" to stored["state"].asString,"output" to stored["output"].asString,"disk" to disk)
        }finally{directory?.deleteRecursively()}
    }
    record("progress-flood-then-failure") {
        val run=run();run.event("admitted");repeat(2000){run.event("tool_state")};run.event("stopped",mapOf("reason" to "fixture"))
        check(run.events.size==64&&run.events.first()["type"]=="admitted"&&run.events.last()["seq"]==2002)
        mapOf("retained" to run.events.size,"requested" to 2002)
    }
    record("bounded-nonprogress-overflow") {
        val run=run();run.event("admitted");repeat(200){run.event("tool_rejected")};run.event("cancelled")
        check(run.events.size==64&&run.events.first()["type"]=="admitted"&&run.events.last()["type"]=="cancelled")
        mapOf("retained" to run.events.size,"scope" to "arbitrary events: first and newest preserved; no universal boundary-retention claim")
    }
    check(results.values.all {(it as Map<*,*>)["passed"]==true}) { ModelJson.write(results) }
    println("Conversation event cap checks passed: 5 cases, bounded events, preserved tool boundaries, memory/disk completion and owner isolation")
}
