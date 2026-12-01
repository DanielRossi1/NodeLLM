package nodellm.gateway

import nodellm.core.*

fun main() {
    val master = Identity("master","native",Role.MASTER,Scopes.user)
    val storage = UserWorkspace()
    val defaults = SamplingSettings(512,.8,.95,20,.05,1.1,32,42)
    val personal = WorkspaceRoutes(storage,defaults={defaults},tokenLimit={64})
    val request = GenerationRequest.parse("""{"prompt":"test"}""".toByteArray())
    check(personal.personalize(master,request).parameters.maximumTokens == 64)
    val override = GenerationRequest.parse("""{"prompt":"test","parameters":{"temperature":0,"seed":null,"topK":0}}""".toByteArray())
    val applied = personal.personalize(master,override).parameters
    check(applied.temperature == 0.0 && applied.seed == null && applied.topK == 0 && applied.repeatPenalty == 1.1)
    val rolling = GenerationRequest.parse("""{"prompt":"test","parameters":{"rollingContext":true}}""".toByteArray())
    check(personal.personalize(master,rolling).parameters.rollingContext)
    check(runCatching { GenerationRequest.parse("""{"prompt":"test","parameters":{"rollingContext":"true"}}""".toByteArray()) }.isFailure)
    val completion = CompletionRequest.parse("""{"model":"fixture","messages":[{"role":"user","content":"Hi"}],"seed":42,"top_k":20,"min_p":0.05,"repeat_penalty":1.1,"repeat_last_n":32}""".toByteArray())
    check(completion.generation.parameters.seed == 42L && completion.generation.parameters.repeatLastN == 32)
    for (parameter in listOf("\"seed\":1.5","\"seed\":4294967295","\"topK\":1.5","\"minP\":2","\"repeatPenalty\":0","\"repeatLastN\":9000"))
        check(runCatching { GenerationRequest.parse("{\"prompt\":\"Hi\",\"parameters\":{$parameter}}".toByteArray()) }.isFailure)
    check(runCatching { SamplingJson.preset(JsonInput.objectFrom("""{"contextSize":2048,"threads":1,"systemPrompt":"","generation":{"approvalMode":"auto_allowed"}}""".toByteArray())) }.isFailure)
    // Thread planning fields are optional: absent means manual threads with batch equal to decode.
    val threadPreset = SamplingJson.preset(JsonInput.objectFrom("""{"contextSize":2048,"threads":4,"systemPrompt":"","generation":{"maximumTokens":512},"automaticThreads":true,"batchThreads":2}""".toByteArray()))
    check(threadPreset.automaticThreads && threadPreset.batchThreads == 2 && threadPreset.threads == 4)
    val manualPreset = SamplingJson.preset(JsonInput.objectFrom("""{"contextSize":2048,"threads":3,"systemPrompt":"","generation":{"maximumTokens":512}}""".toByteArray()))
    check(!manualPreset.automaticThreads && manualPreset.batchThreads == 0 && manualPreset.threads == 3)
    check(runCatching { SamplingJson.preset(JsonInput.objectFrom("""{"contextSize":2048,"threads":3,"systemPrompt":"","generation":{"maximumTokens":512},"batchThreads":33}""".toByteArray())) }.isFailure)
    check(runCatching { SamplingJson.preset(JsonInput.objectFrom("""{"contextSize":2048,"threads":3,"systemPrompt":"","generation":{"maximumTokens":512},"automaticThreads":"yes"}""".toByteArray())) }.isFailure)
    var writes = 0; var removals = 0
    val id = java.util.UUID.randomUUID().toString()
    val repository = object : ModelRepository {
        override fun preset(id: String) = ModelPreset()
        override fun savePreset(id: String, preset: ModelPreset) { writes++ }
        override fun library() = emptyMap<String,Any?>()
        override fun search(query: String) = emptyMap<String,Any>()
        override fun variants(repository: String) = emptyMap<String,Any>()
        override fun download(repository: String,revision: String,path: String) = Unit
        override fun pauseDownload() = Unit
        override fun resumeDownload() = Unit
        override fun cancelDownload() = Unit
        override fun load(id: String) = Unit
        override fun unload() = Unit
        override fun remove(id: String) { removals++ }
    }
    val control = object : NodeControl {
        override val modelRepository = repository
        override fun snapshot() = emptyMap<String,Any?>()
        override fun configureEngine(contextSize: Int,threads: Int) = Unit
        override fun setSystemPrompt(prompt: String) = Unit
        override fun setPort(port: Int) = Unit
        override fun setSearchKey(secret: String) = Unit
        override fun pickModel() = Unit
        override fun reloadModel() = Unit
    }
    val keys = KeyRegistry(); val key = keys.issue(master,Channel.NATIVE,"client",Scopes.user)
    JobEngine(PriorityScheduler(QueuePolicy()),null).use { engine ->
        val gateway = Gateway(keys,engine,admin=AdminRoutes(keys,engine,QueuePolicy(),ToolPolicy(emptyMap()),control), limiter = RequestRateLimiter.unlimited())
        val path = "/api/admin/models/$id/preset"
        check(gateway.dispatch("GET",path,"Bearer ${key.secret}",null).status == 403)
        check(gateway.nativeDispatch(master,"GET",path,null).status == 200)
        val body = com.google.gson.Gson().toJson(ModelPreset()).toByteArray()
        check(gateway.nativeDispatch(master,"PUT",path,"application/json",body).status == 200 && writes == 1)
        check(gateway.nativeDispatch(master,"DELETE",path,null).status == 405 && removals == 0)
        check(gateway.nativeDispatch(master,"DELETE","/api/admin/models/$id/load",null).status == 405 && removals == 0)
    }
    // Regression: a partial PUT keeps the stored thread planning and cache fields instead of resetting them; explicit values win.
    val stored = ModelPreset(contextSize=4096,threads=3,automatic=true,streaming=true,kvCache=KvCacheMode.Q8_0,automaticThreads=true,batchThreads=2)
    val partial = SamplingJson.preset(JsonInput.objectFrom("""{"contextSize":2048,"threads":3,"systemPrompt":"","generation":{"maximumTokens":512}}""".toByteArray()), stored)
    check(partial.automaticThreads && partial.batchThreads == 2 && partial.kvCache == KvCacheMode.Q8_0 && partial.automatic && partial.streaming) { partial.toString() }
    val explicit = SamplingJson.preset(JsonInput.objectFrom("""{"contextSize":2048,"threads":3,"systemPrompt":"","generation":{"maximumTokens":512},"automaticThreads":false,"batchThreads":0,"kvCache":"F16"}""".toByteArray()), stored)
    check(!explicit.automaticThreads && explicit.batchThreads == 0 && explicit.kvCache == KvCacheMode.F16)
    check(runCatching { SamplingJson.preset(JsonInput.objectFrom("""{"contextSize":2048,"threads":3,"systemPrompt":"","generation":{"maximumTokens":512},"automaticThreads":null}""".toByteArray()), stored) }.isFailure)
    // Weights in RAM is an optional boolean: absent keeps the stored value, explicit values win, and it cannot combine with streaming.
    val ramStored = ModelPreset(weightsInRam = true)
    check(SamplingJson.preset(JsonInput.objectFrom("""{"contextSize":2048,"threads":3,"systemPrompt":"","generation":{"maximumTokens":512}}""".toByteArray()), ramStored).weightsInRam)
    check(!SamplingJson.preset(JsonInput.objectFrom("""{"contextSize":2048,"threads":3,"systemPrompt":"","generation":{"maximumTokens":512},"weightsInRam":false}""".toByteArray()), ramStored).weightsInRam)
    check(SamplingJson.preset(JsonInput.objectFrom("""{"contextSize":2048,"threads":3,"systemPrompt":"","generation":{"maximumTokens":512},"weightsInRam":true}""".toByteArray())).weightsInRam)
    check(runCatching { SamplingJson.preset(JsonInput.objectFrom("""{"contextSize":2048,"threads":3,"systemPrompt":"","generation":{"maximumTokens":512},"weightsInRam":"yes"}""".toByteArray())) }.isFailure)
    check(runCatching { SamplingJson.preset(JsonInput.objectFrom("""{"contextSize":2048,"threads":3,"systemPrompt":"","generation":{"maximumTokens":512},"weightsInRam":true,"streaming":true}""".toByteArray())) }.isFailure)
    println("Preset gateway checks passed: implicit defaults, explicit sampling overrides, extended completion schema, native-only changes, strict routes cannot delete weights through preset/load")
}
