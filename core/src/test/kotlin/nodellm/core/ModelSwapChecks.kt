package nodellm.core

/** Regression: the resident engine is released before the new load, and a failed load restores the previous model. */
fun main() {
    val events = mutableListOf<String>()
    var resident: String? = "A"
    val swap = ModelSwap<String>(release = { events += "release"; resident = null })
    fun plan(id: String): () -> Unit {
        events += "plan:$id"
        return { events += "load:$id"; if (id == "broken") error("unsupported GGUF"); resident = id }
    }
    // Success: planning sees the old engine, then release precedes the load.
    swap.replace("B", "A", ::plan)
    check(events == listOf("plan:B", "release", "load:B") && resident == "B") { events.toString() }

    // Failure after release: the previous model is planned and loaded again, and the error says so.
    events.clear(); resident = "B"
    val failure = runCatching { swap.replace("broken", "B", ::plan) }.exceptionOrNull() as? ModelSwapFailure
    check(failure != null && failure.previousRestored && resident == "B") { events.toString() }
    check(events == listOf("plan:broken", "release", "load:broken", "release", "plan:B", "load:B")) { events.toString() }
    check(failure!!.message!!.contains("unsupported GGUF") && failure.message!!.contains("previous model was loaded again"))

    // No previous model: nothing is loaded and the caller is told to choose again.
    events.clear(); resident = "B"
    val empty = runCatching { swap.replace("broken", null, ::plan) }.exceptionOrNull() as? ModelSwapFailure
    check(empty != null && !empty.previousRestored && empty.message!!.contains("choose a model again")) { events.toString() }
    check(events == listOf("plan:broken", "release", "load:broken")) { events.toString() }

    // A rejected target fails in planning, before the resident engine is released.
    events.clear(); resident = "B"
    val rejected = runCatching { swap.replace("C", "B") { error("context exceeds the model") } }
    check(rejected.isFailure && resident == "B" && events.isEmpty()) { events.toString() }
    println("Model swap checks passed: release before load, rollback to the previous model, no previous model and rejected targets")
}
