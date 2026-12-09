package nodellm.core

import com.google.gson.GsonBuilder
import java.io.File
import java.math.BigInteger

fun main(args: Array<String>) {
    val root = File(args.single()).also { check(it.mkdir()) }
    val results = mutableListOf<Map<String, Any?>>()
    fun checkFile(name: String, file: File, context: Int = 32768, expected: Long?) {
        val descriptor = runCatching { ModelDescriptor.inspect(file) }
        val bytes = descriptor.getOrNull()?.kvBytes(context)
        results += mapOf("name" to name, "context" to context, "expected" to expected, "actual" to bytes,
            "state" to if (descriptor.isFailure) "REFUSED" else if (bytes == null) "UNKNOWN" else "KNOWN",
            "pass" to (bytes == expected))
    }
    val valid = HybridGgufFixture.write(root, "valid")
    checkFile("valid", valid, expected = 483459072L) // 18 recurrent layers x 280576 x 4 x (1 + 3 snapshot rows)
    for (key in HybridGgufFixture.common) {
        val name = "zero-" + key.replace('.', '-')
        checkFile(name, HybridGgufFixture.write(root, name, mapOf(key to HybridGgufFixture.u32(0))), expected = null)
    }
    for ((index, value) in listOf(HybridGgufFixture.Value(6, 256f), HybridGgufFixture.Value(6, Float.NaN),
        HybridGgufFixture.Value(7, true), HybridGgufFixture.Value(8, "256"), HybridGgufFixture.Value(10, 256L),
        HybridGgufFixture.Value(9, 4 to listOf(256L))).withIndex()) {
        val name = "wrong-wire-$index"
        checkFile(name, HybridGgufFixture.write(root, name, mapOf("attention.key_length" to value)), expected = null)
    }
    val optional = listOf("attention.key_length" to 483459072L, "attention.value_length" to 483459072L,
        "attention.head_count_kv" to 886112256L)
    for ((key, expected) in optional) {
        val name = "absent-" + key.replace('.', '-')
        checkFile(name, HybridGgufFixture.write(root, name, absent = setOf(key)), expected = expected)
    }
    checkFile("missing-state-size", HybridGgufFixture.write(root, "missing-state-size", absent = setOf("ssm.state_size")), expected = null)
    checkFile("mtp", HybridGgufFixture.write(root, "mtp", mapOf("nextn_predict_layers" to HybridGgufFixture.u32(1))), expected = null)
    checkFile("swa", HybridGgufFixture.write(root, "swa", mapOf("attention.sliding_window" to HybridGgufFixture.u32(128))), expected = null)
    checkFile("overflow", HybridGgufFixture.write(root, "overflow", mapOf("ssm.inner_size" to HybridGgufFixture.u32(0xffffffffL),
        "ssm.state_size" to HybridGgufFixture.u32(0xffffffffL))), expected = null)
    checkFile("mask-count", HybridGgufFixture.write(root, "mask-count", mapOf("attention.recurrent_layers" to
        HybridGgufFixture.mask(List(23) { true }))), expected = null)
    val truncated = File(root, "truncated.gguf").also { it.writeBytes(valid.readBytes().dropLast(1).toByteArray()) }
    checkFile("truncated", truncated, expected = null)
    checkFile("zero-context-argument", valid, context = 0, expected = null)
    // Independent arbitrary-precision oracle: F16 dense attention cells plus F32 recurrent state with 1 + 3 rows
    // (the base state and the n_rs_seq = 3 rollback snapshots of llama-memory-recurrent.cpp, as KvLayout counts them).
    fun expected(context: Int, recurrent: Int): Long {
        val cells = ((context.toLong() + 255L) / 256L * 256L).toBigInteger()
        val dense = cells * BigInteger.valueOf((24L - recurrent) * 2048L)
        val state = BigInteger.valueOf(recurrent.toLong()) * BigInteger.valueOf(280576L) * BigInteger.valueOf(4L) * BigInteger.valueOf(4L)
        return (dense + state).longValueExact()
    }
    for (recurrent in listOf(0, 6, 12, 18, 24)) {
        val file = HybridGgufFixture.write(root, "matrix-$recurrent", mapOf("attention.recurrent_layers" to
            HybridGgufFixture.mask(List(24) { it < recurrent })))
        for (context in listOf(128, 255, 256, 257, 1024, 8192, 32768))
            checkFile("matrix-$recurrent-$context", file, context, expected(context, recurrent))
    }
    val mismatches = results.count { it["pass"] != true }
    println(GsonBuilder().serializeNulls().create().toJson(mapOf("cases" to results.size, "mismatches" to mismatches,
        "oracleCases" to 35, "results" to results, "phoneActions" to 0, "nativeInferences" to 0)))
    check(mismatches == 0) { "$mismatches portable header cases differ" }
}
