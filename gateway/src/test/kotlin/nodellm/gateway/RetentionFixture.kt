package nodellm.gateway

import com.google.gson.Gson
import java.io.File
import java.security.MessageDigest
import java.util.UUID

internal class RetentionFixture : AutoCloseable {
    val root = File("build/conversation-retention/fixture-${UUID.randomUUID()}").apply { check(mkdirs()) }
    val owner = UUID.randomUUID().toString()
    val directory = root.resolve(MessageDigest.getInstance("SHA-256").digest(owner.toByteArray()).joinToString("") { "%02x".format(it.toInt() and 255) })
    val ids = (0 until 100).map { UUID.randomUUID().toString() }
    val baseline: Map<String, ByteArray>
    init {
        check(directory.mkdirs())
        ids.forEachIndexed { index, id -> directory.resolve("$id.json").writeText(Gson().toJson(row(id, index.toLong()))) }
        baseline = ids.associateWith { directory.resolve("$it.json").readBytes() }
    }
    fun row(id: String, created: Long = 101) = mapOf("id" to id, "state" to "COMPLETED", "createdAt" to created, "output" to "fixture-$created")
    fun admit(store: ConversationStore, id: String = UUID.randomUUID().toString(), active: Set<String> = emptySet()): String {
        store.admit(owner, id, row(id), active); return id
    }
    fun originals(removed: Set<String> = emptySet()) {
        baseline.filterKeys { it !in removed }.forEach { (id, bytes) -> check(directory.resolve("$id.json").readBytes().contentEquals(bytes)) }
    }
    fun ids(store: ConversationStore = ConversationStore(root)) = store.list(owner).map { it.get("id").asString }.toSet()
    override fun close() { check(root.deleteRecursively()) }
}
internal class RetentionCrash : Error("Injected process boundary; no worker or tool is resumed")
