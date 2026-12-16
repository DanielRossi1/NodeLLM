package nodellm.gateway

/** Removing a stored model: busy work refuses it as NodeBusy (409), and the resident or projector model keeps its unload rule. */
fun main() {
    val idle = NodeActivity({ false }, { false }, { false })
    // Model task LOADING or IMPORTING: the target is not the active record yet, so only the busy rule can refuse it.
    val loading = NodeActivity({ false }, { false }, { false }, { true })
    val inference = NodeActivity({ true }, { false }, { false })
    val tools = NodeActivity({ false }, { false }, { true })
    check(runCatching { ModelRemoval.requireRemovable("m2", "m1", null, null, loading) }.exceptionOrNull() is NodeBusy)
    check(runCatching { ModelRemoval.requireRemovable("m2", null, null, null, loading) }.exceptionOrNull() is NodeBusy)
    check(runCatching { ModelRemoval.requireRemovable("m2", "m1", null, null, inference) }.exceptionOrNull() is NodeBusy)
    check(runCatching { ModelRemoval.requireRemovable("m2", null, null, null, tools) }.exceptionOrNull() is NodeBusy)
    // Busy work also refuses the resident model: the busy class wins over the unload message.
    check(runCatching { ModelRemoval.requireRemovable("m1", "m1", null, null, inference) }.exceptionOrNull() is NodeBusy)
    // Idle: the resident model and the projector's model keep their own refusals.
    val resident = runCatching { ModelRemoval.requireRemovable("m1", "m1", null, null, idle) }.exceptionOrNull()
    check(resident is IllegalStateException && resident !is NodeBusy && resident.message == "Unload the model from memory first")
    val projector = runCatching { ModelRemoval.requireRemovable("p1", null, "p1", null, idle) }.exceptionOrNull()
    check(projector is IllegalStateException && projector !is NodeBusy && projector.message == "Unload the model that uses this projector first")
    // Idle and unrelated: allowed.
    ModelRemoval.requireRemovable("m2", "m1", "p1", null, idle)
    // A download in progress refuses removal with its own message, after the busy rule.
    val download = runCatching { ModelRemoval.requireRemovable("m2", "m1", null, "DOWNLOADING", idle) }.exceptionOrNull()
    check(download is IllegalStateException && download !is NodeBusy && download.message == "Wait for the download to finish or pause it first")
    println("Model removal passed: busy model, inference, tools and download refuse with NodeBusy or a wait message; resident and projector rules kept")
}
