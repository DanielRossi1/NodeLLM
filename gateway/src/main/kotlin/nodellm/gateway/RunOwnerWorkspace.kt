package nodellm.gateway

/** Deletes a Work project under the owner lock, the same lock the workspace routes take (see [RunOwnerCleanup.removeProject]). */
internal fun UserWorkspace.deleteProject(user: String, id: String): Boolean = withOwnerLock(user) { projects.delete(user, id); true }

/**
 * Whether the chat or project a run is bound to still exists. An owner that cannot be read counts as present, so damaged
 * storage never causes a run to be removed.
 */
internal fun UserWorkspace.runOwnerExists(user: String, owner: RunOwner, id: String): Boolean = runCatching {
    withOwnerLock(user) { if (owner == RunOwner.CHAT) chat(user, id) != null else projects.known(user, id) }
}.getOrDefault(true)
