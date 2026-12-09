package nodellm.android

import nodellm.core.*
import java.io.File
import kotlin.math.abs

/** Same-build F16 control; never replaces the historical golden files or changes the selected model. */
object KvCacheSmoke {
    fun check(node: NodeRuntime, selected: Boolean = false): Map<String,Any> {
        check(node.modelStorage.activeId()!=null) { "A selected original model is required" }
        val deadline=System.nanoTime()+120_000_000_000L
        while(node.backend.models.isEmpty()) { check(System.nanoTime()<deadline && node.modelTask.state!="FAILED") { "Original model must be restored before testing" };Thread.sleep(100) }
        val active=node.modelStorage.activeId();val presets=node.modelStorage.registry.list().associate { it.id to node.modelStorage.preset(it.id) }
        val model=if(selected)node.modelStorage.registry.get(active!!) else node.modelStorage.registry.list().filter { it.descriptor.architecture=="llama" }.minByOrNull { it.bytes } ?: error("No llama fixture available")
        check(model.descriptor.architecture=="llama") { "This logits probe requires a non-fixed-system llama template" }
        val prompt=listOf(ChatMessage("user","Say hello."));val samples=mutableListOf<Map<String,Any?>>()
        var reference:FloatArray?=null;var referenceText:String?=null
        val golden=File(node.context.filesDir,"smoke").listFiles()?.filter { it.name.startsWith("sampling-baseline") }
            ?.associate { it.name to java.security.MessageDigest.getInstance("SHA-256").digest(it.readBytes()).toList() } ?: emptyMap()
        for(cache in KvCacheMode.entries)NativeBackend().use { backend ->
            val start=System.nanoTime();backend.load(node.modelStorage.registry.file(model.id),model.displayName,512,1,cache=cache)
            val loadMs=(System.nanoTime()-start)/1e6
            val logits=backend.promptLogits(prompt);check(logits.isNotEmpty()&&logits.all { it.isFinite() })
            val control=reference ?: logits.also { reference=it };check(logits.size==control.size)
            val errors=logits.indices.map { abs(logits[it].toDouble()-control[it].toDouble()) }
            fun generate():Pair<String,Double> {
                val text=StringBuilder();val before=System.nanoTime()
                backend.generate(model.displayName,prompt,GenerationParameters(maximumTokens=12,temperature=0.0,nodeClock=FixedClock.NOW),{false}) { text.append(it) }
                return text.toString() to (System.nanoTime()-before)/1e6
            }
            generate() // one warm-up, excluded
            val runs=List(5){generate()};val times=runs.map { it.second }.sorted();val text=runs.first().first
            check(runs.all { it.first==text });if(referenceText==null)referenceText=text
            val measured=backend.memorySnapshot;val kv=(measured["kvBufferBytes"] as Number).toLong()
            val predicted=ModelDescriptor.inspect(node.modelStorage.registry.file(model.id)).kvBytes(512,cache)!!
            check(kv>=predicted && kv-predicted < 65536) { "KV estimate $predicted differs from allocated $kv" }
            samples+=mapOf("cache" to cache.name,"shape" to listOf(logits.size),"dtype" to "float32","minimum" to logits.min(),"maximum" to logits.max(),
                "maximumAbsoluteError" to errors.max(),"meanAbsoluteError" to errors.average(),
                "rangeNormalizedMaxError" to errors.max()/(control.max()-control.min()).toDouble(),
                "argmaxMatchesF16" to (logits.indices.maxBy { logits[it] }==control.indices.maxBy { control[it] }),
                "greedyTextMatchesF16" to (text==referenceText),"predictedKvBytes" to predicted,"buffers" to measured,
                "loadMs" to loadMs,"requestLatencyMs" to mapOf("warmups" to 1,"samples" to 5,"median" to times[2],"p90" to times[4],"p99" to times[4]),
                "processPssBytesAfter" to android.os.Debug.getPss()*1024L)
        }
        check(node.modelStorage.activeId()==active && presets.all { (id,preset)->node.modelStorage.preset(id)==preset })
        for((name,hash) in golden)check(java.security.MessageDigest.getInstance("SHA-256").digest(File(node.context.filesDir,"smoke/$name").readBytes()).toList()==hash)
        return mapOf("formats" to samples,"fixtureModel" to model.displayName,"selectedWeightsInSeparateBackend" to selected,"contextSize" to 512,"threads" to 1,
            "backend" to CpuBackend.report,"defaultPresetsUnchanged" to true,"historicalBaselinesUnchanged" to true,
            "qualityScope" to "Single fixture logits/greedy only; no task dataset or general quality/speed claim")
    }
}
