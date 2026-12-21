package nodellm.core

/** Status payload helpers: each reader degrades alone, so one failing sensor never blanks the whole page. */
object SnapshotFields {
    /**
     * Runs [block]; on failure records "name: reason" in [failures] and returns [fallback].
     * Any Throwable degrades the field, except VM-wide failures (VirtualMachineError), which must propagate.
     */
    fun <T> read(failures: MutableList<String>, name: String, fallback: T, block: () -> T): T = try {
        block()
    } catch (error: VirtualMachineError) {
        throw error
    } catch (error: Throwable) {
        failures += "$name: ${error.javaClass.simpleName}"; fallback
    }

    /** JSON cannot carry NaN or Infinity: such numbers become null, recursively, so the rest of the payload stays valid. */
    fun finite(value: Any?): Any? = when (value) {
        is Double -> value.takeIf { it.isFinite() }
        is Float -> value.takeIf { it.isFinite() }?.toDouble()
        is Map<*, *> -> value.entries.associate { (key, item) -> key.toString() to finite(item) }
        is List<*> -> value.map { finite(it) }
        else -> value
    }

    /** Battery temperature in Celsius from the platform's tenths of a degree; null when the reading is absent, never a fake value. */
    fun celsiusFromTenths(tenths: Int?): Double? = tenths?.let { it / 10.0 }
}
