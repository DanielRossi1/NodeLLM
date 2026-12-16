package nodellm.android

import nodellm.core.ModelDescriptor
import nodellm.core.ModelFit
import nodellm.core.ModelMemory
import nodellm.gateway.ImageMemory

/**
 * RAM verdict of an image model in the library: the image estimate at its family's default canvas, judged with the [ModelFit]
 * verdicts as text models. [availableBytes] is the budget the load gate (ModelLoadPlan) compares with: measured free RAM plus the
 * release credit, without the reclaim allowance of [nodellm.core.ResidentBudget], so the listing never promises a load the gate refuses.
 * A family without a known default stays UNKNOWN, with a reason.
 */
internal object ImageModelMemory {
    fun assessment(descriptor: ModelDescriptor, availableBytes: Long): Map<String, Any?> {
        val family = requireNotNull(descriptor.imageFamily) { "Not an image model" }
        val canvas = ImageMemory.defaultSize(family)
        // The image estimate already carries its activation and fixed margin, so the runtime reserve is zero.
        val estimate = canvas?.let { ImageMemory.estimate(descriptor.bytes, family, it.first, it.second) }
        val memory = ModelMemory(weightsBytes = descriptor.bytes, kvBytes = null, estimatedBaseBytes = estimate, contextSize = 0,
            ramAvailableBytes = availableBytes, exceedsAvailable = null, metadataVerified = true, computeBytes = 0L)
        return ModelFit.assess(memory) + mapOf("basis" to "ESTIMATE", "imageWidth" to canvas?.first, "imageHeight" to canvas?.second,
            "reason" to if (canvas == null) "There is no RAM estimate for image family \"$family\"." else null)
    }
}
