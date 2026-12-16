package nodellm.gateway

import java.io.File
import java.io.IOException
import java.util.UUID
import nodellm.core.RecordNamespaces

/** Port contract, run against the file adapter and the in-memory fake: both must answer every case identically. */
private fun contract(label: String, root: RecordNamespaces) {
    check(root.names().isEmpty() && !root.has("ns")) { "$label: a new root is empty" }
    check(root.open("ns").names() == null && root.open("ns").read("a.json") == null) { "$label: a missing namespace reads as absent" }
    check(!root.open("ns").exists("a.json") && root.open("ns").length("a.json") == null) { "$label: missing record has no length" }
    check(!root.open("ns").delete("a.json")) { "$label: deleting a missing record reports false" }
    check(runCatching { root.open("ns").writeAtomic("a.json", byteArrayOf(1), "fail") }.isFailure) { "$label: write into a missing namespace fails" }
    check(root.create("ns") && root.has("ns") && root.names() == listOf("ns")) { "$label: create makes one visible namespace" }
    val records = root.open("ns")
    check(records.names()!!.isEmpty()) { "$label: a new namespace has no records" }
    check(records.create() && records.create() && records.names() == emptyList<String>()) { "$label: store create is idempotent" }
    records.writeAtomic("a.json", "old".toByteArray(), "fail")
    check(records.exists("a.json") && records.length("a.json") == 3L && records.read("a.json")!!.decodeToString() == "old") { "$label: write then read" }
    records.writeAtomic("a.json", "new!".toByteArray(), "fail")
    check(records.read("a.json")!!.decodeToString() == "new!") { "$label: replace keeps one record" }
    val injected = runCatching { records.writeAtomic("a.json", "lost".toByteArray(), "fail") { if (it == "rename") throw IOException("injected") } }
    check(injected.exceptionOrNull() is IOException && records.read("a.json")!!.decodeToString() == "new!") { "$label: a failed rename keeps the old bytes" }
    check(records.names() == listOf("a.json")) { "$label: a failed write leaves no temporary record visible" }
    check(records.delete("a.json") && !records.delete("a.json") && records.read("a.json") == null) { "$label: delete removes once" }
    for (bad in listOf("", ".", "..", ".hidden", "a/b", "../escape", "a b.json")) {
        check(runCatching { records.read(bad) }.exceptionOrNull() is IllegalArgumentException) { "$label: invalid name '$bad' is rejected" }
        check(runCatching { root.open(bad) }.exceptionOrNull() is IllegalArgumentException) { "$label: invalid namespace '$bad' is rejected" }
    }
    check(root.delete("ns") && !root.has("ns") && root.names().isEmpty()) { "$label: delete removes the namespace" }
}

fun main() {
    val directory = File("build/record-store-contract/${UUID.randomUUID()}").apply { check(mkdirs()) }
    try {
        contract("file adapter", FileRecordNamespaces(directory))
        contract("memory fake", MemoryRecordNamespaces())
    } finally { directory.deleteRecursively() }
    println("Record store contract checks passed: file adapter and in-memory fake agree")
}
