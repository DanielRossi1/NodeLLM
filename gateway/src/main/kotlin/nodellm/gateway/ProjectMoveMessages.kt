package nodellm.gateway

/** Actionable refusal of a move onto an existing file: both files named, their contents compared, and the exact retry. */
internal object ProjectMoveMessages {
    fun conflict(from: String, to: String, moving: String, existing: String): String {
        val fromPart = "$from has ${ProjectLimits.utf8Length(moving)} bytes, sha256 ${ProjectBase.sha256(moving).take(12)}"
        val toPart = "$to has ${ProjectLimits.utf8Length(existing)} bytes, sha256 ${ProjectBase.sha256(existing).take(12)}"
        return "Cannot move $from to $to: $to already exists with different content ($toPart; $fromPart). Both files are unchanged. " +
            "To replace $to with $from, retry: project.move_file path=$from to=$to overwrite=true. The replaced text stays in the history."
    }
}
