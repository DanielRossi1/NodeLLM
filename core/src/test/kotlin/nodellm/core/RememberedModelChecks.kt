package nodellm.core

/** Regression (23 November, phone): an explicit unload then a parked master request must load the last chosen model. */
private class MapStore(val values: MutableMap<String, String> = mutableMapOf()) : RememberedModel.Store {
    override fun read(key: String): String? = values[key]
    override fun write(key: String, value: String?): Boolean { if (value == null) values.remove(key) else values[key] = value; return true }
}

private fun model(id: String, fileName: String, name: String) = LocalModel(id, fileName, name, 1L, "0".repeat(64),
    ModelDescriptor("llama", name, "Q8_0", listOf("text"), 2048L, 1L), 0L)

fun main() {
    val store = MapStore()
    val memory = RememberedModel(store)
    val minicpm = model("a", "model-a.gguf", "MiniCPM5")
    val other = model("b", "model-b.gguf", "Other")
    check(memory.target(listOf(minicpm, other)) == null) { "Nothing is remembered on a new install" }
    check(memory.remember(minicpm.fileName))
    // An unload removes only the active selection on the phone, never this memory: the store keeps the file name.
    store.values.remove("model-file")
    check(memory.target(listOf(minicpm, other)) == minicpm) { "The parked request loads the last chosen model after an unload" }
    check(memory.target(listOf(other)) == null) { "A remembered model that is no longer registered is not loaded" }
    // Upgrade path: a node that only has the earlier "model-file" key keeps its model.
    val legacy = MapStore(mutableMapOf("model-file" to other.fileName))
    check(RememberedModel(legacy).target(listOf(minicpm, other)) == other)
    // Deleting another model keeps the memory; deleting the remembered one clears it.
    check(memory.forget(other.fileName) && memory.fileName() == minicpm.fileName)
    check(memory.forget(minicpm.fileName) && memory.fileName() == null && memory.target(listOf(minicpm)) == null)
    checkTextMemory()
    println("Remembered model checks passed: last model survives unload, upgrade read, forgotten on delete")
}

/** Regression: an image load rewrites the last chosen model, so the text model to return to needs its own memory. */
private fun checkTextMemory() {
    val text = model("a", "model-a.gguf", "Text")
    val image = LocalModel("b", "model-b.gguf", "Image", 1L, "0".repeat(64),
        ModelDescriptor(null, "Image", "F16", emptyList(), null, 1L, imageFamily = "sd1"), 0L)
    val registered = listOf(text, image)
    val store = MapStore()
    val memory = RememberedModel(store)
    check(memory.lastText(registered) == null) { "Nothing is offered on a new install" }
    check(memory.rememberText(image) && memory.textFileName() == null) { "An image model is never stored as the text memory" }
    check(memory.rememberText(text) && memory.remember(image.fileName))
    check(memory.lastText(registered) == text) { "The text memory survives an image choice" }
    check(memory.lastText(listOf(image)) == null) { "A removed text model is not offered" }
    check(RememberedModel(MapStore(mutableMapOf("last-model-file" to image.fileName))).lastText(registered) == null) { "Image-only history offers no text model" }
    check(RememberedModel(MapStore(mutableMapOf("model-file" to image.fileName, "last-text-model-file" to image.fileName))).lastText(registered) == null) { "An image model is never returned by any key" }
    check(RememberedModel(MapStore(mutableMapOf("model-file" to text.fileName))).lastText(registered) == text) { "Upgrade: the legacy key names a text model" }
    check(memory.forget(text.fileName) && memory.textFileName() == null && memory.lastText(registered) == null) { "Deleting the text model forgets the text memory" }
    check(memory.setText(text.fileName) && memory.forget(image.fileName) && memory.textFileName() == text.fileName) { "Deleting another model keeps the text memory" }
}
