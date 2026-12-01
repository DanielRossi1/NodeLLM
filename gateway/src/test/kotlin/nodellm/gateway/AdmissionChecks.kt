package nodellm.gateway

import nodellm.core.*
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicInteger

fun main() {
    val now=AtomicLong();val store=AdmissionReceipts(now::get,ttl=100,perOwner=2,clients=2,masters=2)
    val routes=AdmissionRoutes(store);val user=Identity("owner","key",Role.USER,Scopes.user);val master=user.copy(userId="master",role=Role.MASTER)
    val token=UUID.randomUUID().toString();val resource=UUID.randomUUID().toString();val calls=AtomicInteger()
    val entered=CountDownLatch(1);val release=CountDownLatch(1)
    fun body(id: String)="""{"prompt":"Fixture","requestId":"$id"}""".toByteArray()
    fun read(id: String,actor: Identity=user)=routes.handle(actor,"GET","/api/admissions/$id",null,byteArrayOf()) { error("GET must never dispatch") }!!
    fun submit(id: String,actor: Identity=user,path: String="/api/jobs")=routes.handle(actor,"POST",path,"application/json",body(id)) { clean ->
        check(!JsonInput.objectFrom(clean).has("requestId"));calls.incrementAndGet();Reply.json(202,mapOf("id" to resource))
    }!!
    val worker=Thread {
        val reply=routes.handle(user,"POST","/api/jobs","application/json",body(token)) {
            calls.incrementAndGet();entered.countDown();check(release.await(5,TimeUnit.SECONDS));Reply.json(202,mapOf("id" to resource))
        }!!;check(reply.status==202)
    }.apply { start() }
    check(entered.await(5,TimeUnit.SECONDS))
    try {
        check(read(token).status==202 && read(token).body.contains("PENDING"))
        check(read(token,user.copy(userId="foreign")).status==404)
        check(submit(token).status==409 && submit(token,path="/api/conversations/runs").status==409)
        check(submit(UUID.randomUUID().toString()).status==202)
        check(submit(UUID.randomUUID().toString()).status==429)
        // Client capacity cannot block the native master; the slow action holds no receipt monitor.
        check(submit(UUID.randomUUID().toString(),master).status==202)
        now.set(1000);check(read(token).status==202) // An action still in progress cannot be evicted/re-admitted.
        check(submit(token).status==409)
    } finally { release.countDown();worker.join(5000);check(!worker.isAlive) }
    check(calls.get()==3)
    check(read(token).status==404) // Retention expired. Missing does not dispatch or retry.
    check(AdmissionRoutes().handle(user,"GET","/api/admissions/$token",null,byteArrayOf()) { error("restart replay") }!!.status==404)
    check(read(token,user.copy(scopes=emptySet())).status==403)
    for(value in listOf("null","false","1","\"1-1-1-1-1\"","\"${token.uppercase()}\""))
        check(routes.handle(user,"POST","/api/jobs","application/json","""{"prompt":"x","requestId":$value}""".toByteArray()) { error("invalid admitted") }!!.status==400)
    val rejected=UUID.randomUUID().toString()
    check(routes.handle(user,"POST","/api/jobs","application/json",body(rejected)) { Reply.error(400,"BAD_FIXTURE","Rejected") }!!.status==400)
    check(read(rejected).body.contains("REJECTED") && read(rejected).body.contains("BAD_FIXTURE"))
    val uncertain=UUID.randomUUID().toString()
    check(routes.handle(master,"POST","/api/jobs","application/json",body(uncertain)) { error("reply lost after potential side effect") }!!.status==503)
    check(read(uncertain,master).body.contains("UNKNOWN") && submit(uncertain,master).status==409)
    CompletionFixture().use { fixture ->
        val request=UUID.randomUUID().toString()
        fun call(method: String,path: String,data: ByteArray=byteArrayOf())=fixture.gateway.dispatch(method,path,"Bearer ${fixture.key.secret}","application/json",data)
        val admitted=call("POST","/api/jobs",body(request));check(admitted.status==202)
        val id=JsonInput.objectFrom(admitted.body.toByteArray()).get("id").asString
        val receipt=call("GET","/api/admissions/$request");check(receipt.status==200)
        val value=JsonInput.objectFrom(receipt.body.toByteArray());check(value.get("id").asString==id && value.get("endpoint").asString=="/api/jobs")
        check(call("POST","/api/jobs",body(request)).status==409)
        check(fixture.engine.scheduler.list(fixture.identity).size==1)
        fixture.keys.revoke(fixture.master,Channel.NATIVE,fixture.identity.clientId)
        check(call("GET","/api/admissions/$request").status==401)
    }
    ConversationFixture().use { fixture ->
        check(fixture.gateway.dispatch("PATCH","/api/profile","Bearer ${fixture.key.secret}","application/json",
            """{"approvalMode":"auto_allowed"}""".toByteArray()).status==200)
        val request=UUID.randomUUID().toString()
        val data="""{"requestId":"$request","prompt":"Use code","tools":["code.run"],"parameters":{"maximumTokens":64}}""".toByteArray()
        fun call(method: String,path: String)=fixture.gateway.dispatch(method,path,"Bearer ${fixture.key.secret}","application/json",data)
        val admitted=call("POST","/api/conversations/runs");check(admitted.status==202) { admitted.body }
        val id=JsonInput.objectFrom(admitted.body.toByteArray()).get("id").asString
        fixture.terminal(id);val count=fixture.executions.get();check(count==1)
        check(call("POST","/api/conversations/runs").status==409)
        check(JsonInput.objectFrom(call("GET","/api/admissions/$request").body.toByteArray()).get("id").asString==id)
        check(fixture.executions.get()==count)
    }
    println("Admission checks passed: owner/read scope, auth revocation, strict UUID, pending/concurrent duplicate rejection, reserved master capacity, bounded retention, no job/tool replay")
}
