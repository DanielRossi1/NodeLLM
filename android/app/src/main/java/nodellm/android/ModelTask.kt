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
    fun view() = mapOf("state" to state, "message" to message, "modelId" to modelId)
}
