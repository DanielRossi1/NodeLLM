package nodellm.android

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import android.os.Process
import com.google.gson.Gson
import com.google.gson.JsonParser
import java.io.File
import java.security.MessageDigest

/** Test APK only: explicit cached contract fixtures, zero submissions or saved user data writes. */
class VisualSemanticInstrumentation : Instrumentation() {
    private lateinit var arguments: Bundle
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments); this.arguments = arguments ?: Bundle(); start()
    }
    override fun onStart() {
        val report = linkedMapOf<String, Any>("passed" to false, "inferences" to 0, "pid" to Process.myPid())
        try {
            val node = (targetContext.applicationContext as NodeApplication).node
            check(node.engine.idle()) { "Work is active; postpone semantic checks" }
            val name = arguments.getString("fixture").orEmpty()
            require(Regex("visual-semantic-[a-f0-9-]{36}\\.json").matches(name))
            val file = File(targetContext.cacheDir, name).canonicalFile
            require(file.parentFile == targetContext.cacheDir.canonicalFile && file.length() in 1..2_000_000)
            val bytes = file.readBytes()
            val tests = JsonParser.parseString(bytes.toString(Charsets.UTF_8)).asJsonArray
            val visual = Class.forName("nodellm.gateway.VisualPresentation")
            val shape = visual.getMethod("hasShape", String::class.java, String::class.java)
            val instance = visual.getField("INSTANCE").get(null)
            val results = tests.map { item ->
                val test = item.asJsonObject
                val source = test.get("source")?.asString ?: test["spec"].toString()
                val kind = test["kind"].asString
                val actual = shape.invoke(instance, "```$kind\n$source\n```", kind) as Boolean
                check(actual == test["valid"].asBoolean) { test["name"].asString }
                mapOf("name" to test["name"].asString, "accepted" to actual)
            }
            check(node.engine.idle())
            report.putAll(mapOf("passed" to true, "fixtures" to tests.size(), "results" to results,
                "fixtureSha256" to MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) },
                "scope" to "Actual Android semantic preflight only; not inference, recovery or model quality"))
        } catch (error: Throwable) { report["error"] = error.stackTraceToString() }
        finish(if (report["passed"] == true) Activity.RESULT_OK else Activity.RESULT_CANCELED,
            Bundle().apply { putString("stream", Gson().toJson(report)) })
    }
}
