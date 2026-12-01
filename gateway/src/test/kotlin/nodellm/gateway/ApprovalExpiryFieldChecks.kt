package nodellm.gateway

import com.google.gson.JsonParser

/** the approval expiry is an optional epoch in saved tool details; any other value is refused. */
fun main() {
    fun details(extra: String) = JsonParser.parseString(
        "{\"name\":\"code.run\",\"arguments\":{},\"state\":\"WAITING_APPROVAL\",\"approval\":\"PENDING\",\"startedAt\":1700000000000" + extra + "}").asJsonObject
    WorkspaceToolDetails.validate(details(",\"approvalExpiresAt\":1700000900000"))
    WorkspaceToolDetails.validate(details(""))
    check(runCatching { WorkspaceToolDetails.validate(details(",\"approvalExpiresAt\":\"soon\"")) }.isFailure) { "text expiry must be refused" }
    check(runCatching { WorkspaceToolDetails.validate(details(",\"approvalExpiresAt\":0")) }.isFailure) { "zero epoch must be refused" }
    println("Approval expiry field checks passed: optional epoch accepted, other values refused")
}
