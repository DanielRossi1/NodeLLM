package nodellm.android

import nodellm.gateway.ToolExecution

/** Raw program stdout of a sandbox run; [ToolExecution.output] is the model-facing text with a status header. */
internal fun ToolExecution.stdout(): String = metadata["stdout"] as? String ?: output
