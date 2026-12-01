package nodellm.core

import java.io.File
import java.nio.file.Files

private fun identity(model: String = "a".repeat(64), variant: String = "armv8.2_2", version: Long = 17) = TuningIdentity(
    TuningIdentity.deviceFingerprint(mapOf("abi" to "arm64-v8a", "sdk" to "36", "fingerprint" to "build-1", "clusters" to "4+4")),
    version, model, "cpu", variant, "8bb3cf0d")

private fun entry(key: String) = TuningEntry(TuningCache.SCHEMA, key, 2, 4, 1_700_000_000_000L,
    listOf(CandidateEvidence("decode", 2, listOf(9.0, 9.1, 8.9), 9.0, 9.1, 0.01, true, null)), "complete")

fun main() {
    val base = identity().key()
    check(base.matches(Regex("[a-f0-9]{64}")))
    check(base == identity().key()) { "same identity gives the same key" }
    check(identity(model = "b".repeat(64)).key() != base) { "model hash is part of the key" }
    check(identity(variant = "armv9.2_2").key() != base) { "CPU variant is part of the key" }
    check(identity(version = 18).key() != base) { "app version is part of the key" }
    check(identity().copy(llamaCommit = "other").key() != base) { "llama commit is part of the key" }
    val beforeTimingFix = TuningIdentity.sha256(listOf("device=${identity().deviceFingerprint}", "app=17", "model=${"a".repeat(64)}",
        "backend=cpu", "variant=armv8.2_2", "llama=8bb3cf0d").joinToString("\n"))
    check(base != beforeTimingFix) { "results measured before the timing fix never match a current key" }
    check(identity().copy(backend = "opencl").key() != base) { "backend is part of the key" }
    check(TuningIdentity.deviceFingerprint(mapOf("a" to "1", "b" to "2")) == TuningIdentity.deviceFingerprint(mapOf("b" to "2", "a" to "1")))
    check(TuningIdentity.deviceFingerprint(mapOf("a" to "1")) != TuningIdentity.deviceFingerprint(mapOf("a" to "2")))

    val directory = Files.createTempDirectory("tuning-cache").toFile()
    try {
        val cache = TuningCache(directory)
        check(cache.get(base) == null) { "empty cache has no entry" }
        cache.put(entry(base))
        check(cache.get(base) == entry(base)) { "entry round-trips" }
        check(!File(directory, "$base.partial").exists()) { "no partial file remains after a write" }

        File(directory, "$base.json").writeText("{ not json")
        check(cache.get(base) == null) { "corrupt file is ignored" }
        File(directory, "$base.json").writeText(com.google.gson.Gson().toJson(entry(base).copy(schema = 99)))
        check(cache.get(base) == null) { "unknown schema is ignored" }
        File(directory, "$base.json").writeText(com.google.gson.Gson().toJson(entry("c".repeat(64))))
        check(cache.get(base) == null) { "entry for another key is ignored" }
        File(directory, "$base.json").writeText(com.google.gson.Gson().toJson(entry(base).copy(decode = 0)))
        check(cache.get(base) == null) { "out-of-range thread count is ignored" }
        File(directory, "$base.json").writeText(com.google.gson.Gson().toJson(entry(base).copy(stopReason = "budget", decode = 1)))
        check(cache.get(base) == null) { "an incomplete sweep is never served, even from an older file" }
        check(runCatching { cache.put(entry(base).copy(stopReason = "budget")) }.isFailure) { "an incomplete sweep is refused on write" }
        File(directory, "$base.json").writeText("x".repeat(70_000))
        check(cache.get(base) == null) { "oversized file is ignored" }

        cache.put(entry(base))
        cache.remove(base)
        check(cache.get(base) == null) { "removed entry is gone" }
        check(runCatching { cache.get("../escape") }.getOrNull() == null) { "path-like keys are refused" }
        check(runCatching { cache.put(entry("short")) }.isFailure) { "invalid key is refused on write" }
    } finally { directory.deleteRecursively() }
    println("TuningCacheChecks passed")
}
