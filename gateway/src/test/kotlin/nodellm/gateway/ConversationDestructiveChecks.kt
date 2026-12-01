package nodellm.gateway

import nodellm.core.*

/** Destructive project changes per model turn, approval per call, and which files the run itself made. */
fun main() {
    fun call(name: String, vararg pairs: Pair<String, String>) = ToolCall("t", name, mapOf(*pairs))
    fun newRun() = ConversationRun(Identity("alice", "a", Role.USER, Scopes.user),
        GenerationRequest(listOf(ChatMessage("user", "edit")), "fixture", GenerationParameters(64, 0.0)), emptyList(), 8, 5000)

    // 1. A path is changed destructively once per turn; a later delete or move from it waits for the result.
    val batch = ConversationBatch()
    batch.begin()
    batch.settled(call(ProjectDeleteTool.NAME, "path" to "a.py"), emptyMap())
    check(batch.blockedBy(call(ProjectDeleteTool.NAME, "path" to "a.py")) == "a.py")
    check(batch.blockedBy(call(ProjectMoveTool.NAME, "path" to "a.py", "to" to "z.py")) == "a.py")
    // 2. A create is not destructive; an overwrite is, and it blocks the next delete of that path.
    check(batch.blockedBy(call(ProjectWriteTool.NAME, "path" to "n.py", "content" to "x")) == null)
    batch.settled(call(ProjectWriteTool.NAME, "path" to "b.py", "content" to "x"), mapOf("created" to true))
    check(batch.blockedBy(call(ProjectDeleteTool.NAME, "path" to "b.py")) == null)
    batch.settled(call(ProjectWriteTool.NAME, "path" to "b.py", "content" to "y"), mapOf("created" to false))
    check(batch.blockedBy(call(ProjectDeleteTool.NAME, "path" to "b.py")) == "b.py")
    // 3. A move marks its source; it marks its target only when it replaced a file there.
    batch.settled(call(ProjectMoveTool.NAME, "path" to "c.py", "to" to "d.py"), mapOf("replaced" to false))
    check(batch.blockedBy(call(ProjectDeleteTool.NAME, "path" to "c.py")) == "c.py")
    check(batch.blockedBy(call(ProjectMoveTool.NAME, "path" to "e.py", "to" to "d.py")) == null)
    batch.settled(call(ProjectMoveTool.NAME, "path" to "e.py", "to" to "f.py"), mapOf("replaced" to true))
    check(batch.blockedBy(call(ProjectMoveTool.NAME, "path" to "g.py", "to" to "f.py")) == "f.py")
    // 4. A new turn starts clean.
    batch.begin()
    check(batch.blockedBy(call(ProjectDeleteTool.NAME, "path" to "a.py")) == null)

    // 5. Removing a file the user owns asks, whatever the profile says; a file the run made is removed without a prompt.
    val made = setOf("made.py")
    check(DestructiveCalls.approvalMode(call(ProjectDeleteTool.NAME, "path" to "user.py"), made, "auto_allowed") == "ask")
    check(DestructiveCalls.approvalMode(call(ProjectDeleteTool.NAME, "path" to "made.py"), made, "auto_allowed") == "auto_allowed")
    check(DestructiveCalls.approvalMode(call(ProjectMoveTool.NAME, "path" to "user.py", "to" to "x.py"), made, "auto_read") == "auto_read")
    check(DestructiveCalls.approvalMode(call(ProjectDeleteTool.NAME, "path" to "user.py"), made, "ask") == "ask")
    check(DestructiveCalls.approvalMode(call(ProjectWriteTool.NAME, "path" to "user.py", "content" to "x"), made, "auto_allowed") == "auto_allowed")

    // 6. The run's ownership record: creates add, deletes remove, a move carries the source's status to its target.
    val run = newRun()
    val progress = run.progress
    fun record(tool: ToolCall, failed: Boolean = false, metadata: Map<String, Any?> = emptyMap()) =
        ConversationProgress.record(run, tool, failed = failed, metadata = metadata)
    record(call(ProjectWriteTool.NAME, "path" to "made.py", "content" to "1"), metadata = mapOf("created" to true))
    record(call(ProjectWriteTool.NAME, "path" to "failed.py", "content" to "1"), failed = true, metadata = mapOf("created" to true))
    record(call(ProjectWriteTool.NAME, "path" to "user.py", "content" to "u"), metadata = mapOf("created" to false))
    check(progress.createdInRun == setOf("made.py")) { progress.createdInRun.toString() }
    record(call(ProjectMoveTool.NAME, "path" to "made.py", "to" to "moved.py"), metadata = mapOf("replaced" to false, "removedSource" to false))
    check(progress.createdInRun == setOf("moved.py")) { progress.createdInRun.toString() }
    record(call(ProjectMoveTool.NAME, "path" to "moved.py", "to" to "user.py"), metadata = mapOf("replaced" to true, "removedSource" to false))
    check(progress.createdInRun == setOf("user.py")) { "a moved file replaces the target's status: ${progress.createdInRun}" }
    record(call(ProjectMoveTool.NAME, "path" to "user.py", "to" to "y.py"), metadata = mapOf("removedSource" to true))
    check(progress.createdInRun.isEmpty()) { progress.createdInRun.toString() }
    record(call(ProjectWriteTool.NAME, "path" to "gone.py", "content" to "1"), metadata = mapOf("created" to true))
    record(call(ProjectDeleteTool.NAME, "path" to "gone.py"))
    check(progress.createdInRun.isEmpty())
    println("Conversation destructive checks passed: one destructive change per path per turn, approval per owned file, run ownership tracked")
}
