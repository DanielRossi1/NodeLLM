package nodellm.core

/** Raised when a model swap failed; [previousRestored] tells whether the earlier model was loaded again. */
class ModelSwapFailure(val previousRestored: Boolean, cause: Exception) : IllegalStateException(
    (cause.message ?: "The model could not be loaded.") + " " +
        if (previousRestored) "The previous model was loaded again." else "No model is loaded; choose a model again.", cause)

/**
 * Replaces the resident engine. The engine is released before the new load, so the old and new models never
 * overlap in RAM; the limits planned by [plan] therefore credit the released engine (see [AutomaticLimits]).
 * [plan] runs before the release, so a rejected target leaves the current engine untouched.
 * If the new load fails, [previous] is planned again and loaded.
 */
class ModelSwap<T : Any>(private val release: () -> Unit) {
    fun replace(target: T, previous: T?, plan: (T) -> () -> Unit) {
        val load = plan(target)
        release()
        try {
            load()
        } catch (error: Exception) {
            val restored = previous != null && runCatching { release(); plan(previous)() }.isSuccess
            throw ModelSwapFailure(restored, error)
        }
    }
}
