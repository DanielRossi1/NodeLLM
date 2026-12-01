package nodellm.core

/** Regression: the marker keeps the start time, counts interruptions of one file in a row, and reads older records. */
private class MarkerStore : RememberedModel.Store {
    val values = mutableMapOf<String, String>()
    override fun read(key: String): String? = values[key]
    override fun write(key: String, value: String?): Boolean { if (value == null) values.remove(key) else values[key] = value; return true }
}

fun main() {
    val store = MarkerStore()
    val marker = LoadMarker(store)
    check(marker.begin("model-a.gguf", 1_700L) && marker.interrupted() == InterruptedLoad("model-a.gguf", 1_700L)) { "start time round trip" }
    check(marker.end() && marker.interrupted() == null) { "end clears the record" }
    // A record written before start times were stored is still read: the file name only.
    store.values[LoadMarker.KEY] = "model-b.gguf"
    check(marker.interrupted() == InterruptedLoad("model-b.gguf", null)) { "legacy record" }
    store.values[LoadMarker.KEY] = ""
    check(marker.interrupted() == null) { "blank record is no load" }
    val refusing = object : RememberedModel.Store {
        override fun read(key: String): String? = null
        override fun write(key: String, value: String?): Boolean = false
    }
    check(!LoadMarker(refusing).begin("model-c.gguf", 1L)) { "refused write must not start a load" }
    runCatching { marker.begin("bad|name.gguf", 1L) }.let { check(it.isFailure) { "separator in a file name is refused" } }

    // Interruptions count per file: another file resets the run.
    check(marker.interruptions("model-a.gguf") == 0) { "no interruptions yet" }
    check(marker.noteInterruption("model-a.gguf") && marker.interruptions("model-a.gguf") == 1) { "first interruption" }
    check(marker.noteInterruption("model-a.gguf") && marker.interruptions("model-a.gguf") == 2) { "second interruption in a row" }
    check(marker.interruptions("model-b.gguf") == 0) { "other file has no run" }
    check(marker.noteInterruption("model-b.gguf") && marker.interruptions("model-b.gguf") == 1 && marker.interruptions("model-a.gguf") == 0) { "other file resets the run" }
    check(marker.clearInterruptions() && marker.interruptions("model-b.gguf") == 0) { "a finished load clears the run" }
    println("Load marker checks passed: start time, end, legacy record, refused write, file separator and interruption runs")
}
