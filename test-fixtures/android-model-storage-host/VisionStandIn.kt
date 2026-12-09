package nodellm.android

import nodellm.core.LocalModel

/** Host stand-in of the product VisionNode (which needs the native engine): it records what the loader asked for. */
internal class VisionStatus(val epoch: Long, val modelId: String, val projectorId: String?, val attached: Boolean, val reason: String?)

internal class VisionNode(node: NodeRuntime) {
    var status: VisionStatus? = null
    /** One entry per load: whether a usable pair was planned and whether the RAM plan reserved room for it. */
    val loads = mutableListOf<Pair<Boolean, Boolean>>()
    fun afterLoad(model: LocalModel, pair: ProjectorPair?, reservedOk: Boolean) {
        loads += (pair != null) to reservedOk
        status = VisionStatus(1, model.id, pair?.link?.projectorId, false, pair?.problem ?: if (pair != null && !reservedOk) "The free RAM could not hold the projector, so it loaded text-only." else null)
    }
    fun loadedView(id: String): Map<String, Any?>? = null
}
