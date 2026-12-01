package nodellm.android

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import com.google.gson.Gson
import com.google.gson.JsonParser
import java.io.File
import java.security.MessageDigest

/** Test APK only. No inference, service stop, saved-data write or arbitrary filesystem access. */
class VisualParityInstrumentation : Instrumentation() {
    private lateinit var arguments: Bundle
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments); this.arguments = arguments ?: Bundle(); start()
    }
    override fun onStart() {
        val report = linkedMapOf<String, Any>("passed" to false, "inferences" to 0)
        try {
            runOnMainSync { }
            val node = (targetContext.applicationContext as NodeApplication).node
            check(node.engine.idle()) { "Work is active; postpone parser checks" }
            val name = arguments.getString("fixture").orEmpty()
            require(Regex("visual-parity-[a-f0-9-]{36}\\.json").matches(name))
            val file = File(targetContext.cacheDir, name).canonicalFile
            require(file.parentFile == targetContext.cacheDir.canonicalFile && file.length() in 1..2_000_000)
            val bytes = file.readBytes()
            val tests = JsonParser.parseString(bytes.toString(Charsets.UTF_8)).asJsonArray
            val lexical = Class.forName("nodellm.gateway.VisualJsonInput")
            val normalize = lexical.getMethod("normalize", String::class.java)
            val lexicalInstance = lexical.getField("INSTANCE").get(null)
            val visual = Class.forName("nodellm.gateway.VisualPresentation")
            val shape = visual.getMethod("hasShape", String::class.java, String::class.java)
            val visualInstance = visual.getField("INSTANCE").get(null)
            var shapes = 0
            for (item in tests) {
                val test = item.asJsonObject; val source = test["source"].asString
                val normalized = normalize.invoke(lexicalInstance, source) as String?
                check((normalized != null) == test["accepted"].asBoolean) { test["id"] }
                if (normalized != null) {
                    check(JsonParser.parseString(normalized) == test["value"]) { test["id"] }
                    check((normalized != source) == test["recovered"].asBoolean) { test["id"] }
                }
                if (test.has("kind")) {
                    val kind = test["kind"].asString
                    check(shape.invoke(visualInstance, "```$kind\n$source\n```", kind) == test["accepted"].asBoolean) { test["id"] }
                    shapes++
                }
            }
            check(node.engine.idle())
            report.putAll(mapOf("passed" to true, "fixtures" to tests.size(), "visualPreflights" to shapes,
                "fixtureSha256" to MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) },
                "scope" to "Actual Android visual lexer and preflight; no model task-quality claim"))
        } catch (error: Throwable) { report["error"] = error.stackTraceToString() }
        finish(if (report["passed"] == true) Activity.RESULT_OK else Activity.RESULT_CANCELED,
            Bundle().apply { putString("stream", Gson().toJson(report)) })
    }
}
