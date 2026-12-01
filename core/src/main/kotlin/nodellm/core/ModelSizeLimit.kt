package nodellm.core

/** Download/import cap on GGUF size. Raising it is an explicit master choice in Administration, never automatic. */
object ModelSizeLimit {
    const val DEFAULT_BYTES = 2L shl 30
    const val MINIMUM_BYTES = 64L shl 20
    const val MAXIMUM_BYTES = 32L shl 30
    /** Storage kept free for the system, the app and partial downloads when the cap is automatic. */
    const val STORAGE_RESERVE_BYTES = 4L shl 30

    /** The cap in force: the master's explicit value when set, otherwise the automatic cap from free storage. */
    fun effective(configured: Long?, usableStorageBytes: Long): Long = configured ?: automatic(usableStorageBytes)

    /** Free storage minus the reserve, never below the former fixed default and never above the maximum. */
    fun automatic(usableStorageBytes: Long): Long = (usableStorageBytes - STORAGE_RESERVE_BYTES).coerceIn(DEFAULT_BYTES, MAXIMUM_BYTES)

    /** Actionable message: says the size, the limit and where to change it. */
    fun exceeded(maximumBytes: Long, modelBytes: Long? = null): String {
        val size = modelBytes?.let { "${mib(it)} MiB" } ?: "This model"
        return "$size is above the ${mib(maximumBytes)} MiB model size limit. Raise the model size limit in Administration, then try again."
    }

    private fun mib(bytes: Long): Long = (bytes + (1L shl 20) - 1) shr 20
}
