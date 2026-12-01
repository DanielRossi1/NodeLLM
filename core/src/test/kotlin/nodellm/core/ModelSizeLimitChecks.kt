package nodellm.core

/** Regression (23 November, phone): the automatic download cap follows free storage; an explicit master value is kept. */
fun main() {
    val gib = 1L shl 30
    check(ModelSizeLimit.effective(null, 0) == 2 * gib) { "Unknown storage keeps the former default" }
    check(ModelSizeLimit.effective(null, 8 * gib) == 4 * gib) { "Free storage minus the reserve" }
    check(ModelSizeLimit.effective(null, 100 * gib) == ModelSizeLimit.MAXIMUM_BYTES) { "Capped at the maximum" }
    check(ModelSizeLimit.effective(3 * gib, 100 * gib) == 3 * gib) { "An explicit master value wins over storage" }
    check(ModelSizeLimit.effective(64L shl 20, 0) == 64L shl 20) { "A small explicit value is still honoured" }
    // The OLMoE Q4_0 file (3.67 GiB) is allowed once storage holds it plus the reserve.
    check(ModelSizeLimit.effective(null, 8 * gib) >= 3_939_000_000L) { "3.67 GiB variant within the automatic cap" }
    println("Model size limit checks passed: automatic cap from free storage, explicit value kept")
}
