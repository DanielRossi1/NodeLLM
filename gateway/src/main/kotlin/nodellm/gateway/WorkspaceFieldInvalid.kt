package nodellm.gateway

/**
 * A saved conversation field breaks its schema. [path] names the field (for example messages[3].toolDetails.stdout) and [rule]
 * the expected shape; neither carries the value, so the response and logs never echo conversation content.
 */
internal class WorkspaceFieldInvalid(val path: String, val rule: String) :
    IllegalArgumentException("Invalid conversation field $path: $rule.")
