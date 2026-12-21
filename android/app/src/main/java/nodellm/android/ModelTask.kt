package nodellm.android

/** Background model import/reload state, reported to the master UI instead of toasts. */
class ModelTask {
    @Volatile var state: String = "IDLE"; private set
    @Volatile var message: String = ""; private set
    /** Library model the current or last operation is about, so the UI shows feedback on its row. */
    @Volatile var modelId: String? = null; private set

    @Synchronized
    fun begin(state: String, message: String, model: String? = null): Boolean {
        if (this.state in setOf("IMPORTING", "LOADING")) return false
        this.state = state; this.message = message; modelId = model; return true
    }
    fun finish(failure: String? = null, success: String = "") {
        message = failure ?: success; state = if (failure == null) "READY" else "FAILED"
    }
    /**
     * Runs [work] and always leaves the task finished: any Throwable (an Error from the native loader, an OutOfMemoryError) is a failure,
     * so the task never stays LOADING/IMPORTING and blocking the next model operation. [success] is read only after [work] succeeded.
     */
    fun complete(success: () -> String, onFailure: (Throwable) -> Unit = {}, work: () -> Unit) {
        var failure: String? = null
        try { work() } catch (error: Throwable) {
            runCatching { onFailure(error) }
            failure = error.message?.takeIf { it.isNotBlank() } ?: "Model operation failed."
        } finally {
            finish(failure, if (failure == null) runCatching(success).getOrDefault("") else "")
        }
    }
    fun view() = mapOf("state" to state, "message" to message, "modelId" to modelId)
}
