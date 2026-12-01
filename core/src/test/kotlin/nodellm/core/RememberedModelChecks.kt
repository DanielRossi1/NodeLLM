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
    println("Remembered model checks passed: last model survives unload, upgrade read, forgotten on delete")
}
