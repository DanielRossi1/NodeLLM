package nodellm.android

import com.google.gson.Gson
import nodellm.gateway.ConversationStore
import java.io.File
import java.security.MessageDigest
import java.util.UUID

/** Artificial snapshots exclusively inside this instrumentation's UUID cache directory. */
internal class RetentionTargetFixture(val root: File, seed: Boolean = true) : AutoCloseable {
    val owner: String
    val ids: List<String>
    val directory: File
    val baseline: Map<String, ByteArray>
    init {
        if (seed) {
            check(root.mkdirs()); owner = UUID.randomUUID().toString()
            ids = List(100) { UUID.randomUUID().toString() }
            root.resolve("owner.json").writeText(Gson().toJson(mapOf("owner" to owner, "ids" to ids)))
        } else {
            val meta = com.google.gson.JsonParser.parseString(root.resolve("owner.json").readText()).asJsonObject
            owner = meta["owner"].asString; ids = meta["ids"].asJsonArray.map { it.asString }
        }
        directory = root.resolve(MessageDigest.getInstance("SHA-256").digest(owner.toByteArray()).joinToString("") { "%02x".format(it) })
        if (seed) {
            check(directory.mkdir())
            ids.forEachIndexed { index, id -> directory.resolve("$id.json").writeText(Gson().toJson(row(id, index.toLong()))) }
        }
        baseline = ids.filter { directory.resolve("$it.json").isFile }
            .associateWith { directory.resolve("$it.json").readBytes() }
    }
    fun row(id: String, created: Long = 101) = mapOf("id" to id, "state" to "COMPLETED", "createdAt" to created, "output" to "fixture-$created")
    fun originals(except: Set<String> = emptySet()) {
        baseline.filterKeys { it !in except }.forEach { (id, bytes) -> check(directory.resolve("$id.json").readBytes().contentEquals(bytes)) }
    }
    fun selected(store: ConversationStore = ConversationStore(root)) = store.list(owner).map { it["id"].asString }.toSet()
    fun admit(store: ConversationStore = ConversationStore(root), id: String = UUID.randomUUID().toString()): String {
        store.admit(owner, id, row(id), emptySet()); return id
    }
    fun count() = directory.listFiles()!!.count { it.extension == "json" }
    override fun close() { check(root.deleteRecursively()) }
}
internal class RetentionTargetCrash : Error("Fixture transaction boundary only; no OS kill or work replay")
