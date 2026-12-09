package nodellm.core

import java.security.MessageDigest

/** Everything a measured thread count depends on; any change makes the stored entry unusable. */
data class TuningIdentity(val deviceFingerprint: String, val appVersionCode: Long, val modelSha256: String,
                          val backend: String, val variant: String, val llamaCommit: String) {
    fun key(): String = sha256(listOf("device=$deviceFingerprint", "app=$appVersionCode", "model=$modelSha256",
        "backend=$backend", "variant=$variant", "llama=$llamaCommit", "timing=$TIMING_METHOD", "candidates=${TuningPolicy.CANDIDATE_REVISION}").joinToString("\n"))

    companion object {
        /** Version of the timing method behind every sample. Results measured with another method (such as the zero-valued llama_perf timings) never match. */
        const val TIMING_METHOD = "steady-clock-ms-v2"

        fun sha256(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

        /** Canonical fingerprint from named device fields (sorted, so map order never matters). Free RAM and temperatures are not included. */
        fun deviceFingerprint(fields: Map<String, String>): String =
            sha256(fields.toSortedMap().entries.joinToString("\n") { "${it.key}=${it.value}" })
    }
}
