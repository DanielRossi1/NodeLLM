package nodellm.gateway

import com.google.gson.Gson
import java.io.File
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import nodellm.core.*

private fun submitBound(f: ConversationFixture, user: Identity, project: String?, chat: String?): String =
    f.conversations.submit(user, GenerationRequest(listOf(ChatMessage("user", "Hello")), "fixture",
        GenerationParameters(64, 0.0, approvalMode = "auto_allowed")), if (project != null) listOf(ProjectWriteTool.NAME) else emptyList(),
        true, project, chat)["id"] as String
/** Submits and waits for the terminal state: the per-user limit of active runs stays below its cap. */
private fun doneBound(f: ConversationFixture, user: Identity, project: String?, chat: String?): String {
    val id = submitBound(f, user, project, chat)
    awaitConversationCheck { f.result(id, user)?.get("state")?.asString in ConversationRun.terminalStates }
    return id
}
private fun listed(f: ConversationFixture, user: Identity): Set<String> = f.conversations.list(user).mapTo(mutableSetOf()) { Gson().toJsonTree(it).asJsonObject.get("id").asString }
private fun onDisk(root: File, id: String) = root.walkTopDown().any { it.name == "$id.json" }

/**
 * The startup sweep removes only runs whose every bound owner is gone. A run of a live chat or project, a run with no binding,
 * an active reply and an owner that cannot be read all stay; a second pass finds nothing.
 */
fun main() {
    val root = Files.createTempDirectory("orphan-run-sweep").toFile()
    ConversationFixture(store = ConversationStore(root), projectTools = true).use { f ->
        val liveChat = UUID.randomUUID().toString(); val goneChat = UUID.randomUUID().toString()
        val liveProject = UUID.randomUUID().toString(); val goneProject = UUID.randomUUID().toString()
        // Owners that still exist for the first user; everything else is gone. The lookup is the workspace's in production.
        val alive = setOf("${f.first.userId}|chat|$liveChat", "${f.first.userId}|project|$liveProject")
        val exists: (String, RunOwner, String) -> Boolean = { user, owner, id -> "$user|${owner.key}|$id" in alive }

        val orphanChat = doneBound(f, f.first, null, goneChat)
        val orphanProject = doneBound(f, f.first, goneProject, null)
        val mixed = doneBound(f, f.first, goneProject, liveChat)      // chat still exists: kept
        val liveProjectRun = doneBound(f, f.first, liveProject, null) // project still exists: kept
        val unbound = doneBound(f, f.first, null, null)              // belongs to the user alone: kept
        val foreignOrphan = doneBound(f, f.other, null, goneChat)     // another user, same gone chat: removed for that user

        // A reply still running is never removed, even when its chat is gone.
        val release = AtomicBoolean(false)
        f.answer = { _, _ -> while (!release.get()) Thread.sleep(5); "42" }
        val running = submitBound(f, f.first, null, goneChat)   // the only active run of the first user
        val first = OrphanRunSweep(f.conversations, exists).sweep()
        check(first.removed == 3) { "first pass removes the two orphans of the first user and the foreign one" }
        check(first.kept == listed(f, f.first).size + listed(f, f.other).size) { "kept count matches the runs left on disk: ${first.kept}" }
        check(listed(f, f.first) == setOf(mixed, liveProjectRun, unbound, running)) { "kept runs (the active reply stays): ${listed(f, f.first)}" }
        check(listed(f, f.other).isEmpty()) { "another user's orphan was not removed" }
        check(!onDisk(root, orphanChat) && !onDisk(root, orphanProject) && !onDisk(root, foreignOrphan)) { "orphan records stayed on disk" }
        check(onDisk(root, mixed) && onDisk(root, liveProjectRun) && onDisk(root, unbound)) { "a run with a live owner or no owner was removed" }

        // Once the reply ends its chat is still gone: the next pass removes it, and a third finds nothing.
        release.set(true)
        awaitConversationCheck { f.result(running)?.get("state")?.asString in ConversationRun.terminalStates }
        check(OrphanRunSweep(f.conversations, exists).sweep().removed == 1) { "a finished orphan is removed by the next pass" }
        check(OrphanRunSweep(f.conversations, exists).sweep().removed == 0) { "the sweep is idempotent" }
        check(listed(f, f.first) == setOf(mixed, liveProjectRun, unbound)) { "after the reply: ${listed(f, f.first)}" }
        // An unreadable owner counts as present: the lookup answers true, so nothing is removed.
        check(OrphanRunSweep(f.conversations) { _, _, _ -> true }.sweep().removed == 0) { "an owner that cannot be read must keep its runs" }
    }
    println("OrphanRunSweepChecks PASS")
}
