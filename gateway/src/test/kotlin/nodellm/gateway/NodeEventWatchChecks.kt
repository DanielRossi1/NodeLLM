package nodellm.gateway

/** Phone notifications (17 October): one event per transition of the master's runs, approvals, model task and download. */
fun main() {
    val watch = NodeEventWatch("master")
    fun run(id: String, state: String, output: String? = null, error: String? = null) = mapOf("id" to id, "state" to state, "output" to output, "error" to error)
    val idle = mapOf("state" to "READY", "message" to "Model loaded."); val noDownload = mapOf("state" to "IDLE")
    // Priming: what already finished before the app started is not notified.
    check(watch.observe(listOf(run("old", "COMPLETED", "Old answer")), emptyList(), idle, noDownload).isEmpty())
    check(watch.observe(listOf(run("old", "COMPLETED"), run("a", "GENERATING")), emptyList(), idle, noDownload).isEmpty())
    var events = watch.observe(listOf(run("a", "WAITING_APPROVAL")), emptyList(), idle, noDownload)
    check(events.single().let { it.channel == NodeEventWatch.ACTIONS && it.title == "Approval needed" }) { events.toString() }
    check(watch.observe(listOf(run("a", "WAITING_APPROVAL")), emptyList(), idle, noDownload).isEmpty()) { "no repeat for the same state" }
    events = watch.observe(listOf(run("a", "COMPLETED", "<think>\nplan\n</think>\n\nIl canone è di 850 euro, entro il giorno 5.\n\nDettagli…")), emptyList(), idle, noDownload)
    check(events.single().let { it.title == "Response ready" && it.text == "Il canone è di 850 euro, entro il giorno 5." }) { "preview without reasoning: $events" }
    events = watch.observe(listOf(run("b", "FAILED", error = "Conversation time limit exceeded.")), emptyList(), idle, noDownload)
    check(events.single().title == "Response not completed" && "time limit" in events.single().text)
    // Approvals: clients' tools wait for the master; the master's own runs are already covered above.
    events = watch.observe(emptyList(), listOf(mapOf("id" to "t1", "userId" to "client-7", "tool" to "web.search", "state" to "WAITING_APPROVAL"),
        mapOf("id" to "t2", "userId" to "master", "tool" to "code.run", "state" to "WAITING_APPROVAL")), idle, noDownload)
    check(events.single().let { it.key == "approval:t1" && "web.search" in it.text }) { events.toString() }
    // Model task and download outcomes.
    watch.observe(emptyList(), emptyList(), mapOf("state" to "LOADING", "message" to "Loading Bonsai…"), mapOf("state" to "DOWNLOADING"))
    events = watch.observe(emptyList(), emptyList(), mapOf("state" to "FAILED", "message" to "This file is a vision projector (mmproj), not a language model."),
        mapOf("state" to "COMPLETED", "variant" to mapOf("path" to "SmolLM2-Q4_K_M.gguf")))
    check(events.map { it.title } == listOf("Model not loaded", "Download verified") && "SmolLM2-Q4_K_M.gguf" in events[1].text) { events.toString() }
    check(NodeEventWatch.preview("x".repeat(300))!!.length == 140 && NodeEventWatch.preview("<think>unfinished") == null && NodeEventWatch.preview("```py\ncode") == "code")
    println("Node event checks passed: priming, one event per transition, reasoning-free previews, client approvals only, model and download outcomes")
}
