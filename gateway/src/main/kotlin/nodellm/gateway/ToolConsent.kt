package nodellm.gateway

import nodellm.core.*

/** A client preference can tighten permission, never replace a master's ASK or DENY. */
internal object ToolConsent {
    // Reading a node skill or the requester's own project file has no effect outside the conversation:
    // the master's policy alone decides it. Writes and external actions still follow the profile's approval mode.
    private val readOnly = setOf(BuiltinSkills.NAME, BuiltinSkills.RUN, ProjectWriteTool.READ, UserQuestion.NAME, DocumentReadTool.NAME, CsvTool.NAME)
    /** web.fetch runs unattended only for a URL the conversation already showed; any other URL needs an explicit approval, in every mode. */
    private fun fetchNeedsApproval(run: ToolRun) = (run.tool == "web.fetch" || run.tool == BrowserTool.OPEN) && !FetchProvenance.autoFetchable(run.arguments["url"].orEmpty(), run.trusted)
    private val webReads = setOf("web.search", "web.fetch") + BrowserTool.AUTO_READ
    /** A client's skill is saved only after the master approves it, whatever the policy says. */
    private fun clientSkill(run: ToolRun) = run.tool == ModelSkills.CREATE && run.identity.role != Role.MASTER
    private fun forcePrompt(run: ToolRun) = fetchNeedsApproval(run) || clientSkill(run) ||
        !run.readOnly && run.tool !in readOnly && (run.mode == "ask" || (run.mode == "auto_read" && run.tool !in webReads))
    fun admit(run: ToolRun, policy: ToolPolicy, now: Long) {
        require(run.mode in setOf("policy", "ask", "auto_read", "auto_allowed"))
        when (policy.decide(run.request, now = now)) {
            Decision.DENY -> throw ToolDenied()
            Decision.ALLOW -> if (!forcePrompt(run)) run.state = "QUEUED"
            Decision.ASK -> {
                val nativeConsent = run.identity.role == Role.MASTER && !fetchNeedsApproval(run) &&
                    (run.mode == "auto_allowed" || run.mode == "auto_read" && run.tool in webReads)
                if (nativeConsent) { run.approval = policy.approve(run.request, now, 300_000); run.state = "QUEUED" }
            }
        }
    }
    fun approve(run: ToolRun, policy: ToolPolicy, now: Long) {
        when (policy.decide(run.request, now = now)) {
            Decision.DENY -> throw ToolDenied()
            Decision.ASK -> run.approval = policy.approve(run.request, now, 300_000)
            Decision.ALLOW -> run.confirmedVersion = policy.versionStamp()
        }
    }
    fun permits(run: ToolRun, policy: ToolPolicy, now: Long): Boolean {
        if (policy.decide(run.request, run.approval, now) != Decision.ALLOW) return false
        return !forcePrompt(run) || run.approval != null || run.confirmedVersion == policy.versionStamp()
    }
}
