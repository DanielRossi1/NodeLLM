package nodellm.gateway

import nodellm.core.*

/** Checks a final answer without a tool call against the run's record. A file action that was requested or claimed needs a successful
 *  tool of its kind for the claimed paths; a test claim needs a run after the last change with the claimed count. One correction per run
 *  is shared; what stays unverified is written into the answer as "Not executed" or "Not verified", and the answer sentence that the
 *  note refutes is marked in place, so the reader sees the contradiction instead of a silent note under a false sentence. */
internal object ConversationFinalGate {
    enum class Problem { NONE, ACTION_NOT_PERFORMED, RUN_NOT_VERIFIED }

    /** [forcedTools] restricts the correction to the tools that can perform the missing action (empty for a test run);
     *  [reasons] feed the correction text, [notes] are written into the answer when the run ends unverified and
     *  [contradicted] are the answer's own sentences that a note refutes. */
    class Finding(val problem: Problem, val forcedTools: Set<String> = emptySet(), val reasons: List<String> = emptyList(),
                  val notes: List<String> = emptyList(), val contradicted: Set<String> = emptySet())

    const val CORRECTION_LIMIT = 1
    private const val MINIMUM_CORRECTION_TOKENS = 128
    private const val MARK = " [Contradicted by the note below]"

    /** [projectFiles] yields the project's paths at the end of the run; it is read only when a claim names a path.
     *  [offered] is the run's full tool schema, so a step with tools closed still judges the claims and keeps its notes. */
    fun review(run: ConversationRun, offered: Set<String>, request: String, text: String, reasoning: String,
               projectFiles: () -> Set<String>? = { null }): Finding {
        val progress = run.progress
        val files = lazy(projectFiles)
        val reasons = mutableListOf<String>()
        val notes = mutableListOf<String>()
        val tools = mutableSetOf<String>()
        val contradicted = linkedSetOf<String>()
        var action = false
        var test = false
        var testNoted = false
        // The earlier user requests of this conversation, for a redo ("rifai"); the last user message is the current request.
        val earlier = earlierRequests(run.request.messages)
        val renamePair = RenameRequest.requested(request, earlier)
        for (kind in ClaimLexicon.wanted(request, text + "\n" + reasoning)) {
            if (kind.tools.none { it in offered }) continue
            if (kind == WorkKind.TESTS) {
                // A requested test run must follow the last change; the correction asks for code.run only.
                if (ConversationEvidence.testProblem(progress, Claim(kind, emptyList(), null)) == null) continue
                action = true; testNoted = true
                tools += kind.tools.filter { it in offered }
                reasons += kind.label
                notes += "Not verified: tests were not run successfully (last code.run: ${progress.lastRunError ?: "none after the last change"})."
                continue
            }
            if (kind == WorkKind.RENAME && renamePair != null) {
                // The requested source and target decide: a move in the other direction does not satisfy the request.
                val claim = Claim(kind, listOf(renamePair.first, renamePair.second), null)
                if (ConversationEvidence.performed(progress, claim) && ConversationEvidence.finalProblem(claim, files.value) == null) continue
                action = true
                tools += kind.tools.filter { it in offered }
                reasons += describe(claim)
                notes += "Not executed: ${describe(claim)} (no ${kind.tools.first { it in offered }} succeeded for these paths)."
                continue
            }
            if (ConversationEvidence.actions(progress).any { it.tool in kind.tools }) continue
            action = true
            tools += kind.tools.filter { it in offered }
            reasons += kind.label
            notes += "Not executed: ${kind.label} (no ${kind.tools.first { it in offered }} succeeded)."
        }
        for ((sentence, claim) in ClaimLexicon.claimSentences(text)) {
            if (claim.kind.tools.none { it in offered }) continue
            if (claim.kind == WorkKind.TESTS) {
                if (testNoted) { contradicted += sentence; continue }
                val problem = ConversationEvidence.testProblem(progress, claim) ?: continue
                test = true
                reasons += problem
                notes += "Not verified: $problem."
                contradicted += sentence
            } else {
                val identical = ConversationEvidence.identicalRename(claim)
                val performed = !identical && ConversationEvidence.performed(progress, claim)
                val absent = if (performed && claim.paths.isNotEmpty()) ConversationEvidence.finalProblem(claim, files.value) else null
                if (performed && absent == null) continue
                action = true
                tools += claim.kind.tools.filter { it in offered }
                reasons += describe(claim)
                notes += when {
                    identical -> "Not verified: rename source and target are the same path."
                    performed -> "Not verified: $absent."
                    else -> "Not executed: ${describe(claim)}."
                }
                contradicted += sentence
            }
        }
        val problem = when {
            action -> Problem.ACTION_NOT_PERFORMED
            test -> Problem.RUN_NOT_VERIFIED
            else -> Problem.NONE
        }
        return Finding(problem, if (action) tools else emptySet(), reasons.distinct(), notes.distinct(), contradicted.toSet())
    }

    /** The answer with each contradicted sentence labelled in place; the text itself is not rewritten. */
    fun mark(answer: String, finding: Finding): String = finding.contradicted.fold(answer) { current, sentence ->
        val end = current.indexOf(sentence).takeIf { it >= 0 }?.plus(sentence.length) ?: return@fold current
        current.substring(0, end) + MARK + current.substring(end)
    }

    private fun describe(claim: Claim): String = claim.kind.label + claim.paths.takeIf { it.isNotEmpty() }?.let { " " + it.joinToString(" to ") }.orEmpty()

    fun mayCorrect(run: ConversationRun): Boolean = run.progress.finalCorrections < CORRECTION_LIMIT &&
        run.steps + 1 < run.maximumSteps && run.remainingTokens() >= MINIMUM_CORRECTION_TOKENS

    /** A correction asks for a tool, so it needs a step where tools can still run: closed tools and blocked short-turn calls both say no. */
    fun correctionAllowed(run: ConversationRun, toolsOpen: Boolean): Boolean = toolsOpen && mayCorrect(run)

    private const val NOT_DONE_PREFIX = "The change is not done ("
    private const val NOT_VERIFIED_PREFIX = "Not verified: "

    /** Correction turns the gate injects as user messages: internal, never a request of the user. */
    fun isCorrection(text: String): Boolean = text.startsWith(NOT_DONE_PREFIX) || text.startsWith(NOT_VERIFIED_PREFIX) || PlanAnnouncement.isReprompt(text) || ToolImageStep.isMarker(text)

    /** The user requests before the current one (the last user message), without the gate's own correction turns. */
    fun earlierRequests(messages: List<ChatMessage>): List<String> =
        messages.filter { it.role == "user" && !isCorrection(it.content) }.map { it.content }.dropLast(1)

    fun correction(finding: Finding): String = when (finding.problem) {
        Problem.ACTION_NOT_PERFORMED -> "${NOT_DONE_PREFIX}${finding.reasons.first()}). Call the tool now to make it, or explain in one sentence why you cannot."
        Problem.RUN_NOT_VERIFIED -> "${NOT_VERIFIED_PREFIX}${finding.reasons.first()}. Run the tests now with code.run and report the real result, or say that they were not run."
        Problem.NONE -> ""
    }
}
