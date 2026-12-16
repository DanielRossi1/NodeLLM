package nodellm.android

import nodellm.core.LocalModel

/** The master's stored choice: the loaded file and its name in preferences, and the file remembered for parked requests. */
internal class ModelSelection(private val node: NodeRuntime) {
    /** Stores [model] as the choice and, for a text model, as the text model to return to; false when the store refused any part of it. */
    fun store(model: LocalModel): Boolean = write(model.fileName, model.displayName) &&
        node.remembered.remember(model.fileName) && node.remembered.rememberText(model)

    /**
     * Writes back the choice that was in place before a refused save: [previous] (null clears it), the file
     * [remembered] before (null forgets [chosen]) and the text memory [textBefore]. Returns false when any part could not be written.
     */
    fun restore(previous: LocalModel?, remembered: String?, textBefore: String?, chosen: LocalModel): Boolean {
        val written = write(previous?.fileName, previous?.displayName)
        val memory = if (remembered != null) node.remembered.remember(remembered) else node.remembered.forget(chosen.fileName)
        return written && memory && node.remembered.setText(textBefore)
    }

    private fun write(file: String?, name: String?): Boolean {
        val editor = node.preferences.edit()
        if (file == null) editor.remove("model-file").remove("model-name")
        else editor.putString("model-file", file).putString("model-name", name ?: file)
        return editor.commit()
    }
}
