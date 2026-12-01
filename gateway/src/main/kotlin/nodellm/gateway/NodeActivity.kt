package nodellm.gateway

/** Read-only activity observations, never a maintenance reservation or an owner-data listing. */
class NodeActivity(private val inference: () -> Boolean, private val conversations: () -> Boolean,
                   private val tools: () -> Boolean, private val model: () -> Boolean = { false }) {
    fun snapshot(): Map<String, Boolean> {
        val inferenceBusy = inference(); val conversationBusy = conversations(); val toolsBusy = tools(); val modelBusy = model()
        return mapOf("busy" to (inferenceBusy || conversationBusy || toolsBusy || modelBusy),
            "inference" to inferenceBusy, "conversations" to conversationBusy, "tools" to toolsBusy, "model" to modelBusy)
    }
    /** The caller may already own the model task; it must still respect user work. */
    fun requireIdle(insideModelTask: Boolean = false) {
        val state = snapshot()
        if (state.getValue("inference") || state.getValue("conversations") || state.getValue("tools") ||
            !insideModelTask && state.getValue("model"))
            throw NodeBusy("Wait for conversations, questions, approvals and tools to finish before changing the model.")
    }
}
