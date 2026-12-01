package nodellm.android

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import android.os.Process
import com.google.gson.Gson
import nodellm.gateway.ConversationStore
import java.io.File

/** Test APK only: real Android file operations over generated cache fixtures, never user's journal. */
class RetentionTargetInstrumentation : Instrumentation() {
    private lateinit var args: Bundle
    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); args = arguments ?: Bundle(); start() }
    override fun onStart() {
        val report = linkedMapOf<String, Any>("passed" to false, "inferences" to 0, "pid" to Process.myPid())
        try {
            runOnMainSync { }
            val node = (targetContext.applicationContext as NodeApplication).node
            check(node.engine.idle()) { "Work is active; postpone retention test" }
            val name = args.getString("fixture").orEmpty()
            require(Regex("retention-target-[a-f0-9-]{36}").matches(name))
            val root = File(targetContext.cacheDir, name).canonicalFile
            require(root.parentFile == targetContext.cacheDir.canonicalFile)
            when (args.getString("phase")) {
                "prepare" -> {
                    check(root.mkdir()); report["fileChecks"] = RetentionTargetChecks.check(root)
                    val f = RetentionTargetFixture(root.resolve("reopen"))
                    val id = f.admit(ConversationStore(f.root))
                    ConversationStore(f.root).save(f.owner, id, f.row(id) + ("state" to "WAITING_APPROVAL"))
                    root.resolve("reopen-id").writeText(id)
                    root.resolve("first-pid").writeText(Process.myPid().toString())
                    report["selectedBeforeReopen"] = f.selected().size
                }
                "reopen" -> {
                    check(root.isDirectory)
                    val previous = root.resolve("first-pid").readText().toInt(); check(previous != Process.myPid())
                    val f = RetentionTargetFixture(root.resolve("reopen"), seed = false)
                    val id = root.resolve("reopen-id").readText(); val store = ConversationStore(f.root)
                    check(store.read(f.owner, id)!!["state"].asString == "INTERRUPTED")
                    check(f.selected(store).size == 100 && store.read(java.util.UUID.randomUUID().toString(), id) == null)
                    val stable = f.ids.last(); store.save(f.owner, stable, f.row(stable, 999))
                    val bytes = f.directory.resolve("$stable.json").readBytes()
                    f.admit(store); check(f.directory.resolve("$stable.json").readBytes().contentEquals(bytes))
                    report["differentActualAndroidProcesses"] = true; report["previousPid"] = previous
                    report["nonterminalReadAsInterrupted"] = true; report["newerBytesPreserved"] = true
                    check(root.deleteRecursively()); report["ownCacheFixtureRemoved"] = true
                }
                else -> error("Use prepare or reopen")
            }
            check(node.engine.idle()); report["passed"] = true
            report["scope"] = "Artificial Android conversation journal only; no job/model/tool/approval resumed, no power-loss proof"
        } catch (error: Throwable) { report["error"] = error.stackTraceToString() }
        finish(if (report["passed"] == true) Activity.RESULT_OK else Activity.RESULT_CANCELED,
            Bundle().apply { putString("stream", Gson().toJson(report)) })
    }
}
