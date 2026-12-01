package android.security.keystore

import java.security.spec.AlgorithmParameterSpec

object KeyProperties {
    const val KEY_ALGORITHM_EC = "EC"
    const val PURPOSE_SIGN = 1
    const val PURPOSE_VERIFY = 2
    const val DIGEST_NONE = "NONE"
    const val DIGEST_SHA256 = "SHA-256"
}
class KeyGenParameterSpec : AlgorithmParameterSpec {
    class Builder(alias: String, purposes: Int) {
        fun setAlgorithmParameterSpec(value: AlgorithmParameterSpec) = this
        fun setDigests(vararg value: String) = this
        fun build() = KeyGenParameterSpec()
    }
}
