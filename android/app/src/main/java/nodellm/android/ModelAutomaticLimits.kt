package nodellm.android

import nodellm.core.AutomaticLimits
import nodellm.core.KvFormat
import nodellm.core.LoadPlanner

/** What an Automatic load of [id] would do now: the loader's own plan ([LoadPlanner]), so the UI and the load never disagree.
 *  [fixedPromptTokens] is the node's instructions, the same count the load uses. */
internal fun ModelStorage.automaticLimits(id: String, cache: KvFormat, streamed: Boolean = false, fixedPromptTokens: Int): AutomaticLimits.Limits =
    automaticLimits(nodellm.gateway.ChatModelFile.checked(nodellm.core.ModelDescriptor.describe(registry.file(id))), cache, streamed, fixedPromptTokens,
        free = planningRam(), total = totalRam(), loaded = loadedEngine(id))

/** The same plan for a descriptor already in hand, with the RAM figures read once by the caller (a library listing plans every model against one reading).
 *  [free] is the planning RAM: a speech model about to load is already subtracted ([planningRam]). */
internal fun automaticLimits(descriptor: nodellm.core.ModelDescriptor, cache: KvFormat, streamed: Boolean, fixedPromptTokens: Int,
                             free: Long, total: Long, loaded: AutomaticLimits.Loaded?): AutomaticLimits.Limits {
    val plan = runCatching { LoadPlanner.plan(descriptor, cache, free, total, loaded, true, AutomaticLimits.MINIMUM_CONTEXT, streamed, fixedPromptTokens) }.getOrNull()
        ?: return AutomaticLimits.compute(descriptor, cache, free, loaded, streamed, total, fixedPromptTokens)   // refused: the limits report fits=false
    val computed = AutomaticLimits.compute(descriptor, cache, free, loaded, plan.streamed, total, fixedPromptTokens)
    return computed.copy(contextSize = plan.context, maximumTokens = plan.maximumTokens ?: computed.maximumTokens,
        kvBytes = descriptor.kvBytes(plan.context, cache), streamed = plan.streamed)
}
