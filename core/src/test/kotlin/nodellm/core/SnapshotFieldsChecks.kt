package nodellm.core

fun main() {
    val failures = mutableListOf<String>()
    val good = SnapshotFields.read(failures, "good", 0) { 42 }
    val broken = SnapshotFields.read(failures, "temperatures", listOf<String>()) { error("sensor read failed") }
    check(good == 42 && broken.isEmpty()) { "a failing reader returns its fallback" }
    check(failures == listOf("temperatures: IllegalStateException")) { "the failure is named, not hidden: $failures" }

    val payload = mapOf("ram" to 5L, "battery" to Double.NaN, "nested" to mapOf("temp" to Double.POSITIVE_INFINITY, "cpu" to listOf(1.5f, Float.NaN)))
    val sanitized = SnapshotFields.finite(payload) as Map<*, *>
    check(sanitized["ram"] == 5L && sanitized["battery"] == null) { "NaN becomes null" }
    val nested = sanitized["nested"] as Map<*, *>
    check(nested["temp"] == null && nested["cpu"] == listOf(1.5, null)) { "non-finite numbers are cleared at every depth" }
    println("SnapshotFieldsChecks passed: one failing reader degrades alone, non-finite numbers never reach JSON")
}
