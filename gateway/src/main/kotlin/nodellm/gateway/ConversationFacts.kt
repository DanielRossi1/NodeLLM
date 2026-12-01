package nodellm.gateway

import com.google.gson.JsonObject

/** Facts of a conversation's earlier runs that a continuation's claim check still needs: its successful actions with their paths
 *  and the error of its last code run that failed. Each run journal stores them ("facts"); the next run of the same conversation
 *  inherits them, so a recap of earlier work is judged against what happened, not against an empty run. */
internal data class RunFacts(val actions: List<DoneAction>, val lastRunError: String?) {
    fun toJson(): Map<String, Any?> = mapOf("lastRunError" to lastRunError, "actions" to actions.map { action ->
        mapOf("tool" to action.tool, "paths" to action.paths, "order" to action.order, "output" to action.output) })

    companion object {
        /** Actions kept per conversation; the oldest go first. */
        const val MAXIMUM_ACTIONS = 64
        val EMPTY = RunFacts(emptyList(), null)

        /** The facts a run leaves for its successor: inherited and own actions, the last [MAXIMUM_ACTIONS] kept, and the output tail
         *  only for the last code run, the only output a test claim reads. */
        fun of(progress: RunProgress): RunFacts {
            val all = (progress.inherited + progress.done).takeLast(MAXIMUM_ACTIONS)
            val lastRun = all.indexOfLast { it.tool in WorkKind.TESTS.tools }
            return RunFacts(all.mapIndexed { index, action ->
                if (index == lastRun || action.tool !in WorkKind.TESTS.tools) action else action.copy(output = "") }, progress.lastRunError)
        }

        /** A journal without readable facts (written before this rule, or damaged) gives no facts: the claim check then judges
         *  only the run's own actions, as before. */
        fun parse(json: JsonObject?): RunFacts = runCatching {
            if (json == null) EMPTY else RunFacts(
                json.getAsJsonArray("actions").take(MAXIMUM_ACTIONS).map { element ->
                    val action = element.asJsonObject
                    DoneAction(action.get("tool").asString, action.getAsJsonArray("paths").map { it.asString },
                        action.get("order").asInt, action.get("output").asString)
                },
                json.get("lastRunError")?.takeIf { it.isJsonPrimitive }?.asString)
        }.getOrDefault(EMPTY)
    }
}
