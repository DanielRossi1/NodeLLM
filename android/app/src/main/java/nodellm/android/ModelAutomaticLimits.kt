package nodellm.android

import nodellm.core.AutomaticLimits
import nodellm.core.KvFormat
import nodellm.core.LoadPlanner
import nodellm.core.ModelDescriptor

/** What an Automatic load of [id] would do now: the loader's own plan ([LoadPlanner]), so the UI and the load never disagree.
 *  [fixedPromptTokens] is the node's instructions, the same count the load uses. */
internal fun ModelStorage.automaticLimits(id: String, cache: KvFormat, streamed: Boolean = false, fixedPromptTokens: Int): AutomaticLimits.Limits {
    val descriptor = ModelDescriptor.inspect(registry.file(id)); val loaded = loadedEngine(id)
    val plan = runCatching { LoadPlanner.plan(descriptor, cache, availableRam(), totalRam(), loaded, true, AutomaticLimits.MINIMUM_CONTEXT, streamed, fixedPromptTokens) }.getOrNull()
        ?: return AutomaticLimits.compute(descriptor, cache, availableRam(), loaded, streamed, totalRam(), fixedPromptTokens)   // refused: the limits report fits=false
    val computed = AutomaticLimits.compute(descriptor, cache, availableRam(), loaded, plan.streamed, totalRam(), fixedPromptTokens)
    return computed.copy(contextSize = plan.context, maximumTokens = plan.maximumTokens ?: computed.maximumTokens,
        kvBytes = descriptor.kvBytes(plan.context, cache), streamed = plan.streamed)
}
