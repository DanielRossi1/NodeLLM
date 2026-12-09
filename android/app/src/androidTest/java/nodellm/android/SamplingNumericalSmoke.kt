package nodellm.android

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import nodellm.core.*

/** Baseline and comparison use the same unmodified weights, prompt, context and thread count. */
object SamplingNumericalSmoke {
    fun check(node: NodeRuntime, baseline: Boolean): Map<String, Any> {
        val model = node.modelStorage.registry.list().filter { "text" in it.descriptor.declaredInputs }.minByOrNull { it.bytes }
            ?: error("Import a text GGUF before the numerical smoke")
        val root = File(node.context.filesDir,"smoke").apply { mkdirs() }
        val file = File(root,"sampling-baseline.bin")
        val prompt = listOf(ChatMessage("user","Say hello."))
        NativeBackend().use { backend ->
            backend.load(node.modelStorage.registry.file(model.id),model.displayName,2048,1) // the system prompt alone is about 560 tokens
            val logits = backend.promptLogits(prompt)
            val output = StringBuilder()
            backend.generate(model.displayName,prompt,GenerationParameters(maximumTokens=12,temperature=0.0,nodeClock=FixedClock.NOW),{false}) { output.append(it) }
            if (baseline) {
                val bytes = ByteBuffer.allocate(logits.size*4).order(ByteOrder.LITTLE_ENDIAN)
                logits.forEach { bytes.putFloat(it) }; File(root,"sampling-baseline.partial").apply { writeBytes(bytes.array()); check(renameTo(file)) }
                File(root,"sampling-baseline-output.txt").writeText(output.toString())
                File(root,"sampling-baseline-model.txt").writeText(model.sha256)
            } else {
                check(File(root,"sampling-baseline-model.txt").readText() == model.sha256) { "Weights differ from baseline" }
                val expected = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
                check(expected.remaining() == logits.size*4)
                val reference = FloatArray(logits.size) { expected.float }
                val errors = logits.indices.map { kotlin.math.abs(logits[it].toDouble() - reference[it].toDouble()) }
                val baselineOutput = File(root,"sampling-baseline-output.txt").readText()
                // Evidence first, so a failure still reports how far a runtime change moved the logits.
                File(root,"sampling-compare.json").writeText(com.google.gson.Gson().toJson(mapOf("maximumAbsoluteError" to errors.max(),
                    "meanAbsoluteError" to errors.average(), "relativeError" to errors.max() / (reference.max() - reference.min()),
                    "argmaxBaseline" to reference.indices.maxBy { reference[it] }, "argmaxCurrent" to logits.indices.maxBy { logits[it] },
                    "baselineOutput" to baselineOutput, "currentOutput" to output.toString())))
                check(errors.max() == 0.0 && baselineOutput == output.toString()) { "Default sampling or prompt logits changed" }
            }
            if (!baseline) {
                check(backend.samplingProbe(1,0f,1f,64,false) == 0)
                check(backend.samplingProbe(0,.99f,1f,64,false) == 0)
                check(backend.samplingProbe(0,0f,2f,4,true) == 1)
                check(backend.samplingProbe(0,0f,2f,0,true) == 0)
                fun sample(): String { val text = StringBuilder(); backend.generate(model.displayName,prompt,
                    GenerationParameters(maximumTokens=12,temperature=.8,topK=20,minP=.05,repeatPenalty=1.1,repeatLastN=32,seed=42,nodeClock=FixedClock.NOW),{false}) { text.append(it) }; return text.toString() }
                check(sample() == sample()) { "Fixed seed is not reproducible on the target" }
            }
            return mapOf("baseline" to baseline,"modelSha256" to model.sha256,"tensorShape" to listOf(logits.size),"dtype" to "float32",
                "minimum" to logits.min(),"maximum" to logits.max(),"context" to 2048,"threads" to 1,
                "maximumAbsoluteError" to if (baseline) "not compared" else 0,"meanAbsoluteError" to if (baseline) "not compared" else 0,
                "relativeError" to if (baseline) "not compared" else 0,"greedyOutputMatches" to !baseline,"seededSamplingReproducible" to !baseline,"samplerOperatorsVerified" to !baseline,"taskMetric" to "No task dataset; greedy text regression")
        }
    }
}
