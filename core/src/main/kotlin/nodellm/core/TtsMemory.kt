package nodellm.core

/**
 * RAM one voice (text-to-speech) package takes while it speaks. Both figures are ESTIMATE until measured: the engine is loaded only
 * on demand (unloaded after the idle timeout), and the app has no resident measurement of it yet.
 *
 * The estimate scales the package size. The factor is one measurement (docs/speech.md, run j): loading and speaking the reference
 * package raised the app's peak PSS by [REFERENCE_PEAK_BYTES]. The factor is linear in the package bytes because the engine maps the
 * package's own weights; it is not a general law for other engines, so a second engine family needs its own measurement.
 */
object TtsMemory {
    /** Size of the reference package: the sum of the Supertonic 3 int8 catalog files (the package measured in run j). */
    const val REFERENCE_PACKAGE_BYTES = 145_295_768L

    /** Peak PSS raised by loading and speaking the reference package on the phone (run j): 298 MiB. */
    const val REFERENCE_PEAK_BYTES = 298L shl 20

    const val BASIS_ESTIMATE = "estimate"
    const val BASIS_MEASURED = "measured"

    /** A memory figure and whether it is measured or estimated. */
    data class Figure(val bytes: Long, val basis: String)

    /**
     * Estimated peak RAM of a package of [packageBytes] while speaking. Scaled in two parts so that a package of many gigabytes cannot
     * overflow the product (a manifest allows at most 16 files of 2 GB each).
     */
    fun estimateBytes(packageBytes: Long): Long {
        require(packageBytes > 0) { "A voice package has no size" }
        val whole = packageBytes / REFERENCE_PACKAGE_BYTES * REFERENCE_PEAK_BYTES
        val remainder = packageBytes % REFERENCE_PACKAGE_BYTES * REFERENCE_PEAK_BYTES / REFERENCE_PACKAGE_BYTES
        return whole + remainder
    }

    /** The measured figure when one exists (a positive resident delta), otherwise the estimate from the package size. */
    fun figure(packageBytes: Long, measuredBytes: Long?): Figure =
        measuredBytes?.takeIf { it > 0 }?.let { Figure(it, BASIS_MEASURED) } ?: Figure(estimateBytes(packageBytes), BASIS_ESTIMATE)

    /**
     * The `memory` view of the Status and Models pages. [id] and [name] are null when no voice model is selected; [loaded] is whether
     * the engine is resident now. `residentBytes` is set only while loaded: Status shows memory when loaded, Models shows the figure anyway.
     */
    fun status(id: String?, name: String?, packageBytes: Long?, loaded: Boolean, idleUnloadSeconds: Long,
               measuredBytes: Long? = null): Map<String, Any?> {
        val figure = packageBytes?.let { figure(it, measuredBytes) }
        val state = when { id == null -> STATE_NONE; loaded -> STATE_LOADED; else -> STATE_UNLOADED }
        return mapOf("activeId" to id, "activeName" to name, "state" to state, "loaded" to (state == STATE_LOADED),
            "idleUnloadSeconds" to idleUnloadSeconds, "residentBytes" to if (state == STATE_LOADED) figure?.bytes else null,
            "estimateBytes" to packageBytes?.let { estimateBytes(it) }, "basis" to figure?.basis)
    }

    const val STATE_NONE = "none"
    const val STATE_LOADED = "loaded"
    const val STATE_UNLOADED = "unloaded"
}
