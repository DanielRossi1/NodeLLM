package nodellm.gateway

import com.google.gson.JsonParser
import nodellm.core.*
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private fun tempDir(name: String) = Files.createTempDirectory("purge-$name").toFile().also { it.deleteOnExit() }

/** A decode that runs until [release] is counted down or the job is cancelled, like one that polls the stop callback. */
private fun blockingBackend(release: CountDownLatch) = object : InferenceBackend {
    override val models = listOf(ModelCapabilities("fixture", true))
    override fun generate(model: String, messages: List<ChatMessage>, parameters: GenerationParameters,
                          cancelled: () -> Boolean, onText: (String) -> Unit): GenerationOutcome {
        while (!release.await(10, TimeUnit.MILLISECONDS) && !cancelled()) { }
        return GenerationOutcome(if (cancelled()) FinishReason.CANCELLED else FinishReason.STOP, 1, 1)
    }
    override fun close() = Unit
}

/** BUG-G2 purge: only inactive keys purge, in-flight work is cancelled or waited for before the erase, a user that cannot
 *  stop is refused with nothing deleted, and a key cannot attach to a user whose data is being purged. */
fun main() {
    val master = Identity("master", "native-master", Role.MASTER, Scopes.user)
    val keys = KeyRegistry()
    val queue = QueuePolicy()
    val workspace = UserWorkspace(tempDir("workspace"))
    val eraser = UserDataEraser(workspace, null, knowledge = null, prompts = PromptStore(tempDir("prompts")),
        activity = ActivityStore(tempDir("activity"), now = { 1_000L }), conversations = null, skills = null)
    fun request(text: String) = GenerationRequest(listOf(ChatMessage("user", text)), "fixture", GenerationParameters(16))
    fun clientKey(name: String, scopes: Set<String> = Scopes.user): Pair<String, Identity> {
        val issued = keys.issue(master, Channel.NATIVE, name, scopes)
        return issued.id to keys.details(master, Channel.NATIVE).single { it.first.clientId == issued.id }.first
    }
    fun saveChat(userId: String) = workspace.saveChat(userId, null, JsonParser.parseString("""{"title":"Chat","messages":[]}""").asJsonObject)
    fun stateOf(engine: JobEngine, id: String): Any? = engine.adminJobs(master, Channel.NATIVE).single { it["id"] == id }["state"]
    fun refusedCode(block: () -> Unit): String = (runCatching(block).exceptionOrNull() as? PurgeRefused)?.code ?: "none"

    // 1. An active key is refused and nothing is deleted.
    val (activeId, activeOwner) = clientKey("active")
    saveChat(activeOwner.userId)
    JobEngine(PriorityScheduler(queue), blockingBackend(CountDownLatch(0))).use { engine ->
        val purge = UserPurge(keys, engine, null, eraser, waitMillis = 1_000, pollMillis = 5)
        check(refusedCode { purge.purge(master, Channel.NATIVE, activeOwner) } == "KEY_ACTIVE") { "an active key must not purge" }
        check(workspace.list(activeOwner.userId).size == 1 && keys.status(activeOwner) == KeyStatus.ACTIVE) { "refusal deletes nothing" }
    }

    // 2. A revoked key's running job is cancelled, waited for, and then the data and key are removed together.
    val (runningId, runningOwner) = clientKey("running")
    saveChat(runningOwner.userId)
    val runningLatch = CountDownLatch(1)
    JobEngine(PriorityScheduler(queue), blockingBackend(runningLatch)).use { engine ->
        val job = engine.submit(runningOwner, request("long"))
        val deadline = System.nanoTime() + 5_000_000_000L
        while (stateOf(engine, job.id) != JobState.RUNNING && System.nanoTime() < deadline) Thread.sleep(5)
        keys.revoke(master, Channel.NATIVE, runningId)
        val purge = UserPurge(keys, engine, null, eraser, waitMillis = 5_000, pollMillis = 5)
        check(purge.purge(master, Channel.NATIVE, runningOwner)) { "the purge completes once the job is cancelled" }
        check(workspace.list(runningOwner.userId).isEmpty() && keys.details(master, Channel.NATIVE).none { it.first.clientId == runningId })
        check(stateOf(engine, job.id) == JobState.CANCELLED) { "the running job was cancelled before the erase" }
        check(!engine.scheduler.holdsWork(runningOwner.userId)) { "no work still holds the slot after the purge" }
    }
    runningLatch.countDown()

    // 3. A job that cannot be cancelled keeps the user busy: a bounded wait ends in USER_BUSY and nothing is deleted.
    val (stuckId, stuckOwner) = clientKey("stuck")
    saveChat(stuckOwner.userId)
    val holdLatch = CountDownLatch(1)
    JobEngine(PriorityScheduler(queue), blockingBackend(holdLatch)).use { engine ->
        engine.submit(master, request("hold"))   // Occupies the single inference slot so the client job stays queued.
        val uncancellable = Identity(stuckOwner.userId, stuckOwner.clientId, Role.USER, setOf("inference:submit"))
        engine.submit(uncancellable, request("queued"))
        keys.revoke(master, Channel.NATIVE, stuckId)
        val purge = UserPurge(keys, engine, null, eraser, waitMillis = 300, pollMillis = 5)
        check(refusedCode { purge.purge(master, Channel.NATIVE, stuckOwner) } == "USER_BUSY") { "a user with unstoppable work is refused" }
        check(workspace.list(stuckOwner.userId).size == 1 && keys.details(master, Channel.NATIVE).any { it.first.clientId == stuckId }) {
            "a refused purge keeps the data and the key"
        }

        // 4. While a purge waits, a new key cannot attach to that user; once the work ends the purge succeeds.
        val waiting = UserPurge(keys, engine, null, eraser, waitMillis = 5_000, pollMillis = 5)
        var outcome: Any? = null
        val worker = Thread { outcome = runCatching { waiting.purge(master, Channel.NATIVE, stuckOwner) } }
        worker.start()
        Thread.sleep(150)
        check(refusedCode { waiting.issue(stuckOwner.userId) { error("attach must not run") } } == "USER_BUSY") { "attach to a purging user is refused" }
        check(waiting.issue(null) { "unrelated keys still issue" } == "unrelated keys still issue")
        holdLatch.countDown()
        worker.join(10_000)
        check(outcome == Result.success(true)) { "the purge succeeds after the work finishes: $outcome" }
        check(workspace.list(stuckOwner.userId).isEmpty()) { "the erase runs after the wait" }
        check(waiting.issue(stuckOwner.userId) { "attach allowed again" } == "attach allowed again") { "the gate reopens after the purge" }
    }
    println("User purge checks passed: active keys refused, running work cancelled before erase, unstoppable work gives USER_BUSY with nothing deleted, attach blocked during purge")
}
