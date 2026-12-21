package nodellm.gateway

import nodellm.core.*
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID

/** Regressions: one missing document text broke search for the whole library; purge with an invalid index left cached passages. */
fun main() {
    val root = Files.createTempDirectory("knowledge-damaged").toFile()
    fun sha(user: String) = MessageDigest.getInstance("SHA-256").digest(user.toByteArray()).joinToString("") { "%02x".format(it) }
    try {
        val dir = File(root, sha("alice")).apply { mkdirs() }
        val good = UUID.randomUUID().toString(); val lost = UUID.randomUUID().toString()
        fun index(vararg ids: String) = File(dir, "index.json").writeText(ids.joinToString(",", "[", "]") { """{"id":"$it","name":"doc-${it.take(4)}","characters":40,"addedAt":1}""" })
        File(dir, "$good.txt").writeText("The monthly rent is 850 euro for the flat.")
        index(good, lost)   // `lost` has no text file
        val base = KnowledgeBase(root, null)
        val hits = base.search("alice", "rent")
        check(hits.size == 1 && hits.single().document.id == good) { "search skips the damaged document and still answers" }
        check(base.damaged("alice") == setOf(lost)) { "the damaged document is reported" }
        val identity = Identity("alice", "k", Role.USER, Scopes.user)
        val listing = KnowledgeRoutes(base).handle(identity, "GET", "/api/knowledge", byteArrayOf())!!.body
        val documents = com.google.gson.JsonParser.parseString(listing).asJsonObject.getAsJsonArray("documents").map { it.asJsonObject }
        check(documents.single { it["id"].asString == lost }["damaged"].asBoolean && !documents.single { it["id"].asString == good }["damaged"].asBoolean) { listing }
        check(base.remove("alice", lost) && base.damaged("alice").isEmpty()) { "a damaged document can be removed" }

        // Purge with an invalid index still clears cached passages of that owner.
        base.search("alice", "rent")   // fills the passage cache for `good`
        File(dir, "index.json").writeText("{")
        check(runCatching { base.list("alice") }.isFailure)
        base.purge("alice"); check(!dir.exists())
        dir.mkdirs(); File(dir, "$good.txt").writeText("The cat sleeps all day long in the garden.")
        index(good)
        check(base.search("alice", "rent").isEmpty() && base.search("alice", "cat").size == 1) { "no stale cached passage survives the purge" }
        println("Knowledge damaged-document checks passed: skip, flag, remove, purge clears the cache")
    } finally { root.deleteRecursively() }
}
