package nodellm.android

import nodellm.core.ModelPreset

/** Stand-in for the product's text-based estimate (needs the tool broker and skills, which the host fixture does not have): the measured default-chat size. */
internal fun NodeRuntime.fixedPrompt(@Suppress("UNUSED_PARAMETER") preset: ModelPreset, @Suppress("UNUSED_PARAMETER") modelId: String, @Suppress("UNUSED_PARAMETER") count: Boolean = true) = FixedPromptCount(1204, false)
