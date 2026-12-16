package nodellm.gateway

/** Rules for removing a stored model. Busy work is refused first, with the class every other model operation uses. */
object ModelRemoval {
    /**
     * Throws when [id] cannot be removed now: [NodeBusy] while conversations, tools, inference or a model load or import run
     * (the target may still be loading and not yet the active record); then the resident model and the projector's model
     * keep their unload rules. [downloadState] is the download's state, null when none is running.
     */
    fun requireRemovable(id: String, activeId: String?, attachedProjectorId: String?, downloadState: String?, activity: NodeActivity) {
        activity.requireIdle()
        check(id != activeId) { "Unload the model from memory first" }
        check(attachedProjectorId != id) { "Unload the model that uses this projector first" }
        check(downloadState == null || downloadState !in ACTIVE_DOWNLOAD_STATES) { "Wait for the download to finish or pause it first" }
    }
    private val ACTIVE_DOWNLOAD_STATES = setOf("DOWNLOADING", "VERIFYING", "PAUSING", "CANCELLING")
}
