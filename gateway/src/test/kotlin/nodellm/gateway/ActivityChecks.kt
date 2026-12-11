package nodellm.gateway

import nodellm.core.*
import com.google.gson.JsonParser
import java.nio.file.Files
import java.util.concurrent.TimeUnit

fun main() {
    val folder=Files.createTempDirectory("node-activity").toFile()
    var time=2000L*86_400_000
    val store=ActivityStore(folder) { time }
    try {
        store.record("first",ActivitySample("model<name>","chat",20,5,100,10))
        store.record("first",ActivitySample("model<name>","chat",10,2,50,20))
        store.record("first",ActivitySample("second","api",null,null,12,null))
        val view=ActivityStore(folder) { time }.view("first")
        val rows=view["buckets"] as List<*>
        check(rows.size==2);val row=rows[0] as ActivityBucket
        check(row.requests==2L && row.input==30L && row.output==7L && row.firstTextMs==30L && row.firstTextSamples==2L)
        check((rows[1] as ActivityBucket).unknown==1L)
        check((store.view("other")["buckets"] as List<*>).isEmpty())
        time+=365L*86_400_000;check((store.view("first")["buckets"] as List<*>).isEmpty())
        store.record("first",ActivitySample("new","api",3,1,20,null));check((store.view("first")["buckets"] as List<*>).size==1)
        check(folder.listFiles()!!.none { it.name.contains("first") || it.name.endsWith(".partial") })
        val file=folder.listFiles()!!.single();file.writeText("{broken")
        check(runCatching { store.record("first",ActivitySample("new","chat",1,1,1,1)) }.isFailure)
        check(file.readText()=="{broken") { "Corruption must not be replaced with an empty record" }
    } finally { folder.deleteRecursively() }
    val blocked=Files.createTempFile("node-activity-blocked", ".test").toFile()
    val retry=ActivityStore(blocked) { time }
    check(runCatching { retry.record("u",ActivitySample("m","chat",1,1,1,1)) }.isFailure)
    check(blocked.delete() && blocked.mkdir())
    try {
        retry.record("u",ActivitySample("m","chat",1,1,1,1))
        check(retry.view("u")["incomplete"]==true && ActivityStore(blocked) { time }.view("u")["incomplete"]==true)
    } finally { blocked.deleteRecursively() }
    val futureFolder=Files.createTempDirectory("node-activity-future").toFile()
    var futureTime=3000L*86_400_000
    val future=ActivityStore(futureFolder) { futureTime }
    try {
        future.record("u",ActivitySample("m","chat",1,1,1,1))
        futureTime=2999L*86_400_000
        future.record("u",ActivitySample("m","chat",2,2,1,1))
        futureTime=3000L*86_400_000
        val days=(future.view("u")["buckets"] as List<*>).map { (it as ActivityBucket).day }
        check(days.containsAll(listOf(2999L,3000L))) { "clock rollback keeps the future bucket: $days" }
    } finally { futureFolder.deleteRecursively() }
    val master=Identity("master","native",Role.MASTER,Scopes.user);val keys=KeyRegistry()
    val a=keys.issue(master,Channel.NATIVE,"a",Scopes.user);val b=keys.issue(master,Channel.NATIVE,"b",Scopes.user)
    val recorded=ActivityStore();val backend=object:InferenceBackend {
        override val models=listOf(ModelCapabilities("real-model-id",true))
        override fun close() {}
        override fun generate(model:String,messages:List<ChatMessage>,parameters:GenerationParameters,cancelled:()->Boolean,onText:(String)->Unit):GenerationOutcome {
            onText("answer");return GenerationOutcome(FinishReason.STOP,7,2)
        }
    }
    JobEngine(PriorityScheduler(QueuePolicy()),backend, measured={id,sample->recorded.record(id.userId,sample)}).use { engine ->
        val gateway=Gateway(keys,engine,activity=recorded, limiter = RequestRateLimiter.unlimited())
        check(gateway.dispatch("GET","/api/activity",null,null).status==401)
        val id=keys.authenticate(a.secret)!!
        val job=engine.submit(id,GenerationRequest.parse("""{"prompt":"test"}""".toByteArray()),Endpoints.CHAT_COMPLETIONS)
        val until=System.nanoTime()+TimeUnit.SECONDS.toNanos(5)
        while(engine.result(id,job.id)?.get("state")!=JobState.COMPLETED){check(System.nanoTime()<until);Thread.sleep(5)}
        val first=JsonParser.parseString(gateway.dispatch("GET","/api/activity","Bearer ${a.secret}",null).body).asJsonObject
        check(first.getAsJsonArray("buckets").single().asJsonObject.get("model").asString=="real-model-id")
        check(first.getAsJsonArray("buckets").single().asJsonObject.get("source").asString=="api")
        check(JsonParser.parseString(gateway.dispatch("GET","/api/activity","Bearer ${b.secret}",null).body).asJsonObject.getAsJsonArray("buckets").isEmpty)
        check(gateway.dispatch("GET","/api/activity?userId=a","Bearer ${b.secret}",null).status==404)
        val limits = JsonParser.parseString(gateway.dispatch("PATCH","/api/me/limits","Bearer ${a.secret}","application/json", """{"maximumTokens":32,"dailyTokenLimit":5000}""".toByteArray()).body).asJsonObject
        check(limits.get("maximumTokens").asInt == 32 && limits.get("dailyTokenLimit").asLong == 5000L) { "own limits saved: $limits" }
        check(gateway.dispatch("PATCH","/api/me/limits","Bearer ${a.secret}","application/json", """{"maximumTokens":9999,"dailyTokenLimit":5000}""".toByteArray()).status == 400) { "out of range refused" }
        check(gateway.nativeDispatch(master,"PATCH","/api/me/limits","application/json", """{"maximumTokens":32,"dailyTokenLimit":5000}""".toByteArray()).status == 400) { "master has no client limits" }
    }
    // Activity persistence must not hold the engine lock: submit stays responsive while measured blocks.
    val measuredEntered = java.util.concurrent.CountDownLatch(1); val measuredRelease = java.util.concurrent.CountDownLatch(1)
    val measuredOnce = java.util.concurrent.atomic.AtomicBoolean(false)
    val slowBackend = object : InferenceBackend {
        override val models = listOf(ModelCapabilities("fixture", true))
        override fun generate(model: String, messages: List<ChatMessage>, parameters: GenerationParameters, cancelled: () -> Boolean, onText: (String) -> Unit): GenerationOutcome { onText("x"); return GenerationOutcome(FinishReason.STOP,3,2) }
        override fun close() = Unit
    }
    JobEngine(PriorityScheduler(QueuePolicy()), slowBackend, measured = { _, _ ->
        if (measuredOnce.compareAndSet(false,true)) { measuredEntered.countDown(); check(measuredRelease.await(10, TimeUnit.SECONDS)) }
    }).use { engine2 ->
        val who = Identity("lock-probe","key",Role.USER,Scopes.user)
        val request = GenerationRequest(listOf(ChatMessage("user", "hi")), "fixture", GenerationParameters(16))
        engine2.submit(who, request)
        check(measuredEntered.await(10, TimeUnit.SECONDS)) { "first job reached activity persistence" }
        val secondJob = java.util.concurrent.atomic.AtomicReference<Job>()
        val submitter = Thread { secondJob.set(engine2.submit(who, request)) }.apply { start() }
        submitter.join(2_000)
        check(!submitter.isAlive) { "submit is not blocked by activity persistence" }
        measuredRelease.countDown(); submitter.join(5_000)
        val until2 = System.nanoTime()+TimeUnit.SECONDS.toNanos(10)
        val second = secondJob.get()
        while (second == null || engine2.result(who, second.id)?.get("state") != JobState.COMPLETED) { check(System.nanoTime() < until2) { "second job never completed" }; Thread.sleep(5) }
    }
    println("Activity checks passed: measured model/source/tokens, restart, isolation, bounded retention and corruption preservation")
}
