package nodellm.gateway

import nodellm.core.*

fun rollingQuotaChecks() {
    val master = Identity("master","native",Role.MASTER,Scopes.user)
    val keys = KeyRegistry(); val key = keys.issue(master,Channel.NATIVE,"rolling-quota",Scopes.user,ClientSettings(maximumTokens=16,dailyTokenLimit=16))
    val user = keys.authenticate(key.secret)!!
    val backend = object : InferenceBackend {
        override val models = listOf(ModelCapabilities("test",true,contextSize=128))
        override fun generate(model: String,messages: List<ChatMessage>,parameters: GenerationParameters,
                              cancelled: () -> Boolean,onText: (String) -> Unit): GenerationOutcome {
            throw ContextWindowOverflow() // Preparation, before any decode or generated output.
        }
        override fun close() = Unit
    }
    JobEngine(PriorityScheduler(QueuePolicy()),backend,keys::active,
        admission={ actor,request -> keys.reserve(actor,request.parameters.maximumTokens) }).use { engine ->
        val request = GenerationRequest(listOf(ChatMessage("user","Too long")),null,GenerationParameters(16,rollingContext=true))
        repeat(2) {
            val job = engine.submit(user,request); val deadline = System.nanoTime()+5_000_000_000L
            while (engine.result(user,job.id)?.get("state") != JobState.FAILED) { check(System.nanoTime()<deadline); Thread.sleep(5) }
            val result = engine.result(user,job.id)!!
            check(result["error"].toString().contains("last turn"))
            val usage = keys.details(master,Channel.NATIVE).single().second
            check(usage.usedTokens == 0L && usage.completionTokens == 0L && usage.promptTokens == 0L)
        }
    }
    println("Rolling quota checks passed: prompt preparation rejection gives actionable error, refunds output lease, permits retry")
}
