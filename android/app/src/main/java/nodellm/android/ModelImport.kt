package nodellm.android

import android.net.Uri
import android.provider.OpenableColumns

/** Copies, validates and loads a picked GGUF off the UI thread; progress is in node.modelTask. */
class ModelImport(private val node: NodeRuntime) {
    fun import(uri: Uri) {
        val name = runCatching {
            node.context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull() ?: "GGUF model"
        run("IMPORTING", "Importing $name…", "Model imported: $name") { node.modelStorage.import(uri, name) }
    }

    fun reload() = run("LOADING", "Reloading model…", "Model reloaded with the current settings.") {
        check(node.modelStorage.restore()) { "No imported model to reload." }
    }
    fun load(id: String, name: String, describe: (String) -> String) = run("LOADING", "Loading $name…", "Model loaded: $name", id) {
        try { node.modelStorage.load(id) } catch (error: Exception) {
            // The native message alone ("Unable to load GGUF model") does not say what to do.
            throw IllegalStateException(if (error.message == "Unable to load GGUF model") describe(id) else error.message ?: describe(id), error)
        }
    }

    internal fun run(state: String, start: String, done: String, model: String? = null, work: () -> Unit) {
        node.operations.requireIdle()
        if (!node.modelTask.begin(state, start, model)) throw nodellm.gateway.NodeBusy("Another model operation is in progress.")
        node.notifyUi()
        Thread({
            val failure = try { work(); null } catch (error: Exception) {
                android.util.Log.e("NodeLLM", "Model task failed", error)
                error.message?.takeIf { it.isNotBlank() } ?: "Model operation failed."
            }
            node.modelTask.finish(failure, listOfNotNull(done, node.modelStorage.loadNotice).joinToString(" ")); node.notifyUi()
        }, "nodellm-model-task").start()
    }
}
