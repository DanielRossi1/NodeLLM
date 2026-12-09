package nodellm.gateway
private val SENTENCE_BREAK = Regex("(?<=[.!?])\\s+|\\n+")

/** A successful tool result of this run, kept for the claim check: the tool, the paths it named (source and target for a move),
 *  its order among the run's progress events and, for a code run, the tail of its output. */
internal data class DoneAction(val tool: String, val paths: List<String>, val order: Int, val output: String = "")

/** Evidence rules: a claimed file action needs a successful tool of its kind for the claimed paths; a claimed test run must come
 *  after the last file change and report the claimed count when its output shows one. */
internal object ConversationEvidence {
    /** Output kept per code run: a test summary is normally at the end. */
    const val OUTPUT_TAIL = 8192

    fun paths(arguments: Map<String, String>): List<String> = listOfNotNull(arguments["path"], arguments["to"]).map(::normalize)

    private fun normalize(path: String): String = path.trim().trim('`', '"', '\'').removePrefix("./")

    private fun same(actual: String, claimed: String): Boolean = actual == claimed || actual.endsWith("/$claimed") || claimed.endsWith("/$actual")

    /** A rename whose source and target are the same path moves nothing: such a claim is never performed. */
    fun identicalRename(claim: Claim): Boolean = claim.kind == WorkKind.RENAME && claim.paths.size >= 2 &&
        normalize(claim.paths.first()) == normalize(claim.paths.last())

    /** Successful actions of this conversation so far: the earlier runs' first, then this run's. */
    fun actions(progress: RunProgress): List<DoneAction> = progress.inherited + progress.done

    /** True when a successful tool of the claim's kind covers the claimed paths; a rename with two paths must match both sides. */
    fun performed(progress: RunProgress, claim: Claim): Boolean {
        if (identicalRename(claim)) return false
        val actions = actions(progress).filter { it.tool in claim.kind.tools }
        val wanted = claim.paths.map(::normalize)
        if (claim.kind == WorkKind.RENAME && wanted.size >= 2) return actions.any { action ->
            action.paths.size >= 2 && same(action.paths[0], wanted.first()) && same(action.paths[1], wanted.last()) }
        return actions.isNotEmpty() && wanted.all { path -> actions.any { action -> action.paths.any { same(it, path) } } }
    }

    /** The reason the final project contradicts a file claim, or null when it agrees or [files] (the project's paths at the end
     *  of the run) is unknown. Present paths match as [same]; absent paths match exactly, so "utils.py" is gone when only
     *  "src/utils.py" is left. A rename needs its source gone and its target present. */
    fun finalProblem(claim: Claim, files: Set<String>?): String? {
        if (files == null || claim.paths.isEmpty()) return null
        val paths = claim.paths.map(::normalize)
        fun missing(path: String) = files.none { same(it, path) }
        return when (claim.kind) {
            WorkKind.CREATE, WorkKind.EDIT, WorkKind.RESTORE -> paths.firstOrNull(::missing)?.let { "$it is not in the final project" }
            WorkKind.DELETE -> paths.firstOrNull { it in files }?.let { "$it is still in the final project" }
            WorkKind.RENAME -> when {
                paths.size < 2 -> null
                paths.first() in files -> "${paths.first()} is still in the final project"
                missing(paths.last()) -> "${paths.last()} is not in the final project"
                else -> null
            }
            WorkKind.TESTS -> null
        }
    }

    /** The reason a test claim is not verified, or null: the last code run failed, no code run after the last file change, or a count
     *  the run output contradicts. Earlier runs of the conversation count as well as this one. */
    fun testProblem(progress: RunProgress, claim: Claim): String? {
        progress.lastRunError?.let { return "the last code run did not succeed ($it)" }
        val actions = actions(progress)
        val lastChange = actions.indexOfLast { it.tool in ConversationProgress.CHANGE_TOOLS }
        val lastRun = actions.indexOfLast { it.tool in WorkKind.TESTS.tools }
        if (lastRun < 0 || lastRun < lastChange) return "no test was run after the last change"
        val output = actions[lastRun].output
        val shown = ClaimLexicon.countIn(output) ?: return null
        return if (claim.count != null && claim.count != shown) "the claimed ${claim.count} passed differs from the run output ($shown)" else null
    }

    /** Test counts the answer states without a pass claim ("4 test cases", "4 test") against the executed count of the last run
     *  (passed plus failed). A sentence that claims a pass is judged by [testProblem]; this only reports a count that disagrees. */
    fun countProblems(progress: RunProgress, text: String): List<String> {
        val output = actions(progress).lastOrNull { it.tool in WorkKind.TESTS.tools }?.output.orEmpty()
        val executed = executedCount(output) ?: return emptyList()
        return text.split(SENTENCE_BREAK).filterNot(ClaimTestLexicon::claimsPassed).flatMap { sentence ->
            STATED_COUNT.findAll(sentence).map { it.groupValues[1].toInt() }.filter { it != executed }.map { stated ->
                "Not verified: the answer states $stated tests, but the last run executed $executed." }
        }.distinct()
    }

    /** Passed plus failed in a run output, or null when the output reports neither. */
    fun executedCount(output: String): Int? {
        val passed = ClaimLexicon.countIn(output)
        val failed = FAILED_COUNT.findAll(output).lastOrNull()?.groupValues?.get(1)?.toIntOrNull()
        return if (passed == null && failed == null) null else (passed ?: 0) + (failed ?: 0)
    }

    private val STATED_COUNT = Regex("(?i)(?<![\\p{L}\\p{N}./-])(\\d+)\\s+(?:(?:test|prova)\\s+cases?|casi?\\s+di\\s+(?:test|prova)|tests?|prove)" +
        "(?![\\p{L}\\p{N}_])(?!\\s+(?:passed|passing|pass|passati|superati|passano|failed|falliti))")
    private val FAILED_COUNT = Regex("(?i)(\\d+)\\s+failed")
}
