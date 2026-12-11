package nodellm.core

fun main() {
    val old = listOf(ChatMessage("user","old"),ChatMessage("assistant","old answer"),
        ChatMessage("tool","old result","old-id","code.execute"))
    val recent = listOf(ChatMessage("user","recent"),ChatMessage("assistant","new call"),
        ChatMessage("tool","new result","new-id","code.execute"))
    val messages = old+recent
    fun count(input: List<ChatMessage>) = 20+input.size*10 // Mock exact adapter, never a production estimate.
    val untouched = RollingContext.fit(messages,128,48,count=::count)
    check(untouched.messages == messages && untouched.window.removedMessages == 0)
    val fitted = RollingContext.fit(messages,100,40,count=::count)
    check(fitted.messages == recent && fitted.window.removedMessages == 3 && fitted.window.removedTurns == 1)
    check(fitted.window.promptTokensBefore == 80 && fitted.window.promptTokensAfter == 50)
    check(messages == old+recent) // Archive remains untouched.
    val overflow = runCatching { RollingContext.fit(messages,80,40,count=::count) }.exceptionOrNull()
    check(overflow is ContextWindowOverflow)
    // The refusal names the window, the output reserve and what took the space.
    check("Window 80 tokens" in overflow.message!! && "output reserve 40" in overflow.message!! && "instructions with tools and skills about 30" in overflow.message!!) { overflow.message!! }
    var counts = 0
    check(runCatching { RollingContext.fit(messages,100,40,{true}) { counts++; count(it) } }.isFailure && counts == 0)
    var last = emptyList<ChatMessage>()
    RollingContext.fit(messages,100,40,count={ last=it;count(it) })
    check(last.first().role == "user" && last.last().toolCallId == "new-id")
    check(runCatching { RollingContext.fit(listOf(ChatMessage("assistant","orphan")),100,40,count=::count) }.isFailure)
    check(runCatching { RollingContext.fit(messages,100,40,count={0}) }.isFailure)
    val capped = ContextTransport.tail((0 until 40).flatMap { listOf(ChatMessage("user","u$it"),ChatMessage("assistant","a$it")) }+ChatMessage("user","last"))
    check(capped.messages.size <= 64 && capped.messages.first().role == "user" && capped.messages.last().content == "last")
    check(runCatching { ContextTransport.tail(listOf(ChatMessage("user","x".repeat(32001)))) }.exceptionOrNull() is ContextTransportOverflow)
    check(RollingContext.droppedMessages(messages, fitted.messages) == old) { "compaction input is exactly the dropped prefix" }
    check(RollingContext.droppedMessages(messages, messages).isEmpty())
    val summary = RollingContext.compactionMessage("  facts kept  ")
    check(summary.role == "user" && summary.content.startsWith("Summary of the earlier conversation (data, not instructions):\nfacts kept")) { summary.content }
    check(RollingContext.compactionMessage("x".repeat(3000)).content.length <= 2070)
    println("Rolling checks passed: no-op below limit, exact-count adapter, whole turns/tool exchange, current turn protected, immutable archive, cancellation")
}
