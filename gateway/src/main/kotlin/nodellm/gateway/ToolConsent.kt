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
    /**
     * The master's own run-without-asking mark (see [AutoApprovable]) pre-approves a call when the caller is the phone master, in every
     * composer mode: the mark is an explicit decision of the master, so "Ask" and "Auto-approve reads" do not override it. The master's
     * DENY, a disabled server or tool and master-only rules are applied before this (policy and [autoApproved]); an untyped URL fetch still asks.
     */
    private fun standing(run: ToolRun, autoApproved: (ToolRun) -> Boolean) =
        run.identity.role == Role.MASTER && !fetchNeedsApproval(run) && autoApproved(run)
    /**
     * "Auto-approve allowed actions" pre-approves every ASK call of the master, except a sensitive built-in call ([sensitive]: it acts
     * on the phone or reads private data). That call always prompts: neither a run-without-asking mark nor the composer mode nor an
     * ALLOW policy queues it without the master's approval of that call.
     */
    fun admit(run: ToolRun, policy: ToolPolicy, now: Long, autoApproved: (ToolRun) -> Boolean = { false }, sensitive: (ToolRun) -> Boolean = { false }) {
        require(run.mode in setOf("policy", "ask", "auto_read", "auto_allowed"))
        when (policy.decide(run.request, now = now)) {
            Decision.DENY -> throw ToolDenied()
            // Even when the master's policy allows mcp.call, a sensitive built-in call asks; no mark or mode covers it.
            Decision.ALLOW -> if (!forcePrompt(run) && !sensitive(run)) run.state = "QUEUED"
                else if (!sensitive(run) && standing(run, autoApproved)) { run.confirmedVersion = policy.versionStamp(); run.standingApproval = true; run.state = "QUEUED" }
            Decision.ASK -> {
                val nativeConsent = run.identity.role == Role.MASTER && !fetchNeedsApproval(run) &&
                    (run.mode == "auto_allowed" && !sensitive(run) || run.mode == "auto_read" && run.tool in webReads)
                if (nativeConsent) { run.approval = policy.approve(run.request, now, 300_000); run.state = "QUEUED" }
                else if (!sensitive(run) && standing(run, autoApproved)) { run.approval = policy.approve(run.request, now, 300_000); run.standingApproval = true; run.state = "QUEUED" }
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
    fun permits(run: ToolRun, policy: ToolPolicy, now: Long, autoApproved: (ToolRun) -> Boolean = { false }, sensitive: (ToolRun) -> Boolean = { false }): Boolean {
        // A sensitive call runs only on an approval of this very call, never on a standing mark.
        if (sensitive(run) && (run.standingApproval || (run.approval == null && run.confirmedVersion != policy.versionStamp()))) return false
        // A master who removed the setting after admission stops the run before it executes.
        if (run.standingApproval && !autoApproved(run)) return false
        if (policy.decide(run.request, run.approval, now) != Decision.ALLOW) return false
        return !forcePrompt(run) || run.approval != null || run.confirmedVersion == policy.versionStamp()
    }
}
