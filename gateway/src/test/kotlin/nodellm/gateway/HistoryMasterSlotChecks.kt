package nodellm.gateway

import com.google.gson.JsonObject
import nodellm.core.*

/** BUG-021: client transfers, even abandoned ones awaiting expiry, never refuse the master's history backup. */
fun main() {
    var clock = 1_000L
    val transfers = HistoryTransfers({ _, _, _ -> "{}" }, { _, _ -> JsonObject() }, now = { clock })
    val a = transfers.begin("a", "export"); transfers.begin("b", "export")
    check(runCatching { transfers.begin("c", "export") }.exceptionOrNull() is HistoryBusy) { "client cap of two unchanged" }
    val master = transfers.begin("m", "export", master = true)
    check(runCatching { transfers.begin("m", "export", master = true) }.exceptionOrNull() is HistoryBusy) { "still one transfer per owner" }
    // The master's buffer does not consume a client slot.
    transfers.delete("a", a.get("id").asString)
    transfers.begin("c", "export")
    check(runCatching { transfers.begin("d", "export") }.exceptionOrNull() is HistoryBusy)
    transfers.delete("m", master.get("id").asString)
    transfers.begin("m", "import", 2, "0".repeat(64), master = true)
    // Expiry still frees every buffer.
    clock += 600_001
    transfers.begin("d", "export"); transfers.begin("e", "export")

    // A committed import keeps only its result (for a retried commit): it blocks neither its owner nor the client cap.
    val fresh = HistoryTransfers({ _, _, _ -> "{}" }, { _, _ -> JsonObject() }, now = { clock })
    val digest = java.security.MessageDigest.getInstance("SHA-256").digest("{}".toByteArray()).joinToString("") { "%02x".format(it.toInt() and 255) }
    val upload = fresh.begin("z", "import", 2, digest).get("id").asString
    fresh.append("z", upload, 0, "{}"); fresh.commit("z", upload)
    check(runCatching { fresh.begin("z", "export") }.isSuccess) { "the owner can start a new transfer right after a commit" }
    fresh.begin("p", "export")
    check(runCatching { fresh.commit("z", upload) }.isSuccess) { "a lost-reply retry of the commit still answers" }

    // Through the real routes: the role comes from the identity, never from the request.
    val workspace = UserWorkspace(); val routes = WorkspaceRoutes(workspace)
    fun export(identity: Identity, data: JsonObject = JsonObject()) =
        routes.handle(identity, "POST", "/api/history/export", "application/json", data.toString().toByteArray())!!.status
    val clients = (1..3).map { Identity("client-$it", "key-$it", Role.USER, Scopes.user) }
    check(export(clients[0]) == 201 && export(clients[1]) == 201 && export(clients[2]) == 409)
    check(export(Identity("test-master", "native", Role.MASTER, emptySet())) == 201) { "master refused by client transfers" }
    check(export(clients[2], JsonObject().apply { addProperty("master", true) }) == 400) { "a client cannot claim the master slot" }
    println("History master slot checks passed: client cap, master slot, one per owner, expiry, role from identity only")
}
