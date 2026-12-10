package nodellm.core

/** Reasoning cap of a follow-up step after a successful tool result (Work). */
const val AFTER_RESULT_REASONING_CAP = 256

/** Reasoning cap of a follow-up step after a failed or refused tool call, so the model can reason about a fix. */
private const val AFTER_FAILURE_REASONING_CAP = 512

/** Reasoning cap of the forced tool-call step (action-gate correction). Thinking stays on so the prompt prefix is unchanged;
 *  the grammar admits a short reasoning block before the call, and this cap keeps that block small. */
const val FORCED_CALL_REASONING_CAP = 64

/**
 * Position of a model step inside a Work run, which sets its reasoning cap. The first step uses the effort's full cap
 * ([ReasoningBudget]). A step that follows a successful tool result already has the result in context, so long
 * deliberation rarely adds an answer: it is capped at [AFTER_RESULT_REASONING_CAP]. A step that follows a failed call may
 * need to think about a fix: it gets [AFTER_FAILURE_REASONING_CAP]. Phone follow-up
 * steps spent most of the run's reasoning, and one step ran 1024 reasoning tokens (about 190 s). A stage only lowers a cap.
 */
enum class ReasoningStage(val cap: Int?) {
    FIRST(null),
    AFTER_RESULT(AFTER_RESULT_REASONING_CAP),
    AFTER_FAILURE(AFTER_FAILURE_REASONING_CAP),
    FORCED_CALL(FORCED_CALL_REASONING_CAP)
}
