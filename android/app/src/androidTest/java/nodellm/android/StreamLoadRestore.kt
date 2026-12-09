package nodellm.android

import com.google.gson.Gson
import nodellm.core.ModelPreset
import java.io.File

/**
 * Remembers a model's own preset on disk while a test task replaces it, so a run killed before its finally block cannot leave the
 * temporary preset behind: the next run restores the remembered one first. The marker "none" means the model had no saved preset.
 */
internal class StreamLoadRestore(private val node: NodeRuntime, private val id: String) {
    private val file = File(File(node.context.filesDir, "stream-load-restore").apply { mkdirs() }, "$id.json")
    private val gson = Gson()

    /** Applies a leftover record from an interrupted run; returns true when one existed. */
    fun recover(): Boolean {
        if (!file.exists()) return false
        apply(file.readText()); file.delete(); return true
    }

    /** Writes the record before the first change; [original] is null when the model had no saved preset. */
    fun remember(original: ModelPreset?) {
        val partial = File(file.parentFile, "$id.partial")
        partial.writeText(original?.let { gson.toJson(it) } ?: NONE)
        check(partial.renameTo(file)) { "Could not record the preset to restore" }
    }

    fun restore(original: ModelPreset?) { if (original != null) node.modelStorage.savePreset(id, original) else node.modelPresets.remove(id); file.delete() }

    private fun apply(text: String) { if (text == NONE) node.modelPresets.remove(id) else node.modelStorage.savePreset(id, gson.fromJson(text, ModelPreset::class.java)) }

    private companion object { const val NONE = "none" }
}
