package nodellm.core

/** The tool-image carrier is a user-role message but not a turn boundary: no cut may start at it or drop the real request. */
fun main() {
    val picture = ImageInput("shot", 1, 1) { ByteArray(1) }
    fun carrier() = ChatMessage("user", "${ToolImageCarrier.PREFIX}camera_capture]", images = listOf(picture))
    fun big() = "x".repeat(20_000)
    fun result(id: String) = ChatMessage("tool", big(), id, "camera_capture")

    // Transport: large tool results with a carrier after them. The request stays; with no earlier turn the cut has nowhere to go.
    val oneTurn = listOf(ChatMessage("user", "take a photo"), ChatMessage("assistant", "call"), result("a"), carrier(), ChatMessage("assistant", "call 2"), result("b"))
    check(runCatching { ContextTransport.tail(oneTurn) }.exceptionOrNull() is ContextTransportOverflow) { "the carrier is not a place to cut: the request is never dropped" }
    val twoTurns = listOf(ChatMessage("user", "old question"), ChatMessage("assistant", "z".repeat(5_000))) + oneTurn.subList(0, 4) + listOf(ChatMessage("assistant", "call 2"), ChatMessage("tool", "short", "b", "camera_capture"))
    val tail = ContextTransport.tail(twoTurns.map { if (it.role == "tool" && it.toolCallId == "a") ChatMessage("tool", "y".repeat(31_000), "a", "camera_capture") else it })
    check(tail.messages.first().content == "take a photo" && tail.removedTurns == 1 && tail.removedMessages == 2) { "the cut drops the whole old turn and starts at the real request: ${tail.messages.first()}" }

    // Degradation: an earlier turn that contains a carrier is dropped whole, never from the carrier on.
    val history = listOf(ChatMessage("user", "u0"), ChatMessage("assistant", "a0"), ChatMessage("tool", "t0", "t0", "camera_capture"), carrier(), ChatMessage("assistant", "a0b"),
        ChatMessage("user", "request"), ChatMessage("assistant", "a1"), ChatMessage("tool", "t1", "t1", "camera_capture"))
    val selection = RollingContext.fit(history, 115, 40) { 20 + it.size * 10 } // 8 messages = 100 tokens; 75 available; the carrier-first cut would keep 70
    check(ToolImageCarrier.isRequest(selection.messages.first())) { "the degraded prompt starts at a request, not at a carrier: ${selection.messages.first()}" }
    check(selection.messages.any { it.content == "request" } && selection.window.removedTurns == 1) { "the real request is kept and one turn is counted as removed" }
    println("Carrier boundary checks passed: transport cut, degradation cut, removed-turn count")
}
