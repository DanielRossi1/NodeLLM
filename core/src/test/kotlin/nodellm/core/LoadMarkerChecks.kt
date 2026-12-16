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
    check(marker.begin("model-a.gguf", 1L) && marker.takeInterrupted("model-a.gguf")?.second == 0 && marker.interruptions("model-a.gguf") == 1) { "first interruption" }
    check(marker.begin("model-a.gguf", 2L) && marker.takeInterrupted("model-a.gguf")?.second == 1 && marker.interruptions("model-a.gguf") == 2) { "second interruption in a row" }
    check(marker.interruptions("model-b.gguf") == 0) { "other file has no run" }
    check(marker.begin("model-b.gguf", 3L) && marker.takeInterrupted("model-b.gguf")?.second == 0 && marker.interruptions("model-b.gguf") == 1 && marker.interruptions("model-a.gguf") == 0) { "other file resets the run" }
    check(marker.clearInterruptions() && marker.interruptions("model-b.gguf") == 0) { "a finished load clears the run" }
    // One transaction: marker cleared and streak raised together; a crash between two writes cannot happen (single writeAll).
    check(marker.begin("model-a.gguf", 9L) && marker.takeInterrupted("model-b.gguf") == null && marker.interrupted() != null) { "another file leaves the marker" }
    val counting = object : RememberedModel.Store {
        val inner = MarkerStore(); var singles = 0; var batches = 0
        override fun read(key: String) = inner.read(key)
        override fun write(key: String, value: String?): Boolean { singles++; return inner.write(key, value) }
        override fun writeAll(values: Map<String, String?>): Boolean { batches++; return values.all { (k, v) -> inner.write(k, v) } }
    }
    val atomic = LoadMarker(counting)
    check(atomic.begin("m.gguf", 1L)) ; counting.singles = 0
    val (taken, before) = atomic.takeInterrupted("m.gguf")!!
    check(taken.fileName == "m.gguf" && before == 0 && counting.batches == 1 && counting.singles == 0) { "one batch, no single writes" }
    check(atomic.interrupted() == null && atomic.interruptions("m.gguf") == 1) { "marker gone and count raised together" }
    check(atomic.takeInterrupted("m.gguf") == null && atomic.begin("m.gguf", 2L) && atomic.takeInterrupted("m.gguf")!!.second == 1 && atomic.interruptions("m.gguf") == 2)
    println("Load marker checks passed: start time, end, legacy record, refused write, file separator and interruption runs")
}
