package nodellm.gateway

import nodellm.core.Identity

/** Rules that stop a conversation run early: step and call budgets, repeated failing calls and deleted Work projects. */
internal object ConversationGuards {
    /** Largest step budget a run may ask for; Work runs use all of it so a fix-run-fix cycle fits. */
    const val MAXIMUM_STEPS = 24
    /** Largest tool-call budget of one run; chat keeps [DEFAULT_CALLS], Work uses this value. */
    const val MAXIMUM_CALLS = 20
    const val DEFAULT_CALLS = 6
    /** Consecutive calls that ran nothing (refused, repeated, unchanged or denied) before the tools close for the run. */
    const val IDLE_LIMIT = 6
    /** Identical failing calls in a row that stop the run: the second identical failure is a loop, not progress. */
    const val FAILURE_STREAK_LIMIT = 2
    /** Steps that end with a tool call after the tools closed: the first is repeated without tools, the next one fails the run. */
    const val STERILE_FINAL_LIMIT = 2
    /** Answer to a call identical to an earlier call of the same model turn: it runs once per turn, in chat and Work alike. */
    const val DUPLICATE_IN_STEP = "Duplicate of the previous call in this step; not executed."
    const val LOOP_MESSAGE = "The same call failed twice in a row, so the run was stopped to avoid a loop. Change the arguments or the project file before trying again."
    const val PROJECT_REMOVED = "The Work project was deleted, so this run was stopped. Open another project or Chat to continue."
    private const val PROJECT_CHECK_NANOS = 1_000_000_000L

    /** True when an identical call must not run again in this run: chat only, because Work files change between steps. */
    fun refuses(run: ConversationRun, key: String): Boolean = run.project == null && !run.duplicateCalls.add(key)

    /** Forgets a call that [refuses] admitted but that did not run (full queue, invalid arguments, skipped): the model's identical retry is a
     *  first attempt, not a "Repeated call" that would close the tools. */
    fun release(run: ConversationRun, key: String) { run.duplicateCalls.remove(key) }

    /** Consecutive identical failures of one call; any other executed call in between resets the count. Returns the new count. */
    fun failureStreak(run: ConversationRun, key: String, failed: Boolean): Int {
        // A file change since the last failure starts a new streak: the same call may now succeed on the changed project.
        val changed = run.progress.lastChange != run.progress.failureChange
        val previous = if (changed) 0 else run.lastFailure?.takeIf { it.first == key }?.second ?: 0
        run.lastFailure = if (failed) key to previous + 1 else null
        if (failed) run.progress.failureChange = run.progress.lastChange
        return if (failed) previous + 1 else 0
    }

    /** Identical results close tools only after [RepeatedResults.CLOSE_AT] occurrences, and in Work only when they failed: an unchanged
     *  file read again is progress in Work, not a loop. */
    fun closesTools(run: ConversationRun, repeats: Int, failed: Boolean): Boolean = RepeatedResults.closes(repeats) && (run.project == null || failed)

    /** Checks the project at most once per second per run, so a deleted project stops its run promptly. */
    fun projectRemoved(run: ConversationRun, alive: (Identity, String) -> Boolean): Boolean {
        val project = run.project ?: return false
        val now = System.nanoTime()
        if (now < run.nextProjectCheck) return false
        run.nextProjectCheck = now + PROJECT_CHECK_NANOS
        return !alive(run.identity, project)
    }
}
