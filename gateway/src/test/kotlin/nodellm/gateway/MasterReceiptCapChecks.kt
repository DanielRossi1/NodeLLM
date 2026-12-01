package nodellm.gateway

import nodellm.core.Identity
import nodellm.core.Role
import java.util.UUID

/** BUG-G2 receipts: the phone master is never refused. At its cap it evicts read receipts first, then the oldest settled
 *  ones; pending and unknown outcomes stay. An evicted request ID is still a duplicate, so eviction never allows a second dispatch. */
fun main() {
    val master = Identity("fixture-master", "native", Role.MASTER, setOf("inference:submit", "jobs:read"))
    val client = Identity("fixture-client", "key", Role.USER, setOf("inference:submit", "jobs:read"))
    val receipts = AdmissionReceipts(clock = { 0L }, perOwner = 2, clients = 2, masters = 2)
    fun token() = UUID.randomUUID().toString()
    fun admitted(identity: Identity): Pair<String, String> {
        val token = token(); val id = UUID.randomUUID().toString()
        check(receipts.reserve(identity, token, "/api/jobs") == null)
        receipts.settle(identity, token, Reply.json(202, mapOf("id" to id))); return token to id
    }
    // Two admitted, unread receipts fill the master's cap; a third is still admitted and the oldest settled one goes.
    val (firstToken, _) = admitted(master); val (secondToken, secondId) = admitted(master)
    val third = token(); check(receipts.reserve(master, third, "/api/jobs") == null) { "the master is never refused" }
    check(receipts.read(master, firstToken).status == 404) { "the oldest settled receipt is evicted" }
    check(receipts.reserve(master, firstToken, "/api/jobs")?.status == 409) { "an evicted request ID stays a duplicate" }
    check(receipts.read(master, secondToken).status == 200)
    // A read receipt goes before an unread one.
    receipts.observed(master, secondId)
    val fourth = token(); check(receipts.reserve(master, fourth, "/api/jobs") == null)
    check(receipts.read(master, secondToken).status == 404 && receipts.read(master, third).status == 202) { "read receipts go first" }
    // Unknown outcomes are kept even at the cap: the master is admitted anyway, and nothing unknown is dropped.
    receipts.unknown(master, third)
    check(receipts.reserve(master, token(), "/api/jobs") == null) { "the master is admitted when only pending or unknown receipts remain" }
    check(receipts.read(master, third).status == 200 && receipts.read(master, fourth).status == 202) { "unknown and pending receipts are kept" }
    // Clients keep their own cap; reading a client's job frees its slot.
    val (clientToken, clientId) = admitted(client); admitted(client)
    check(receipts.reserve(client, token(), "/api/jobs")?.status == 429) { "the client share stays capped" }
    receipts.observed(client, clientId)
    // The freed slot takes a request that the node rejects: its receipt stays readable.
    val rejected = token(); check(receipts.reserve(client, rejected, "/api/jobs") == null) { "a read client receipt frees its slot" }
    receipts.settle(client, rejected, Reply.error(400, "BAD", "Rejected."))
    check(receipts.read(client, rejected).body.contains("REJECTED"))
    check(receipts.reserve(client, clientToken, "/api/jobs")?.status == 409) { "a read client receipt keeps its request ID as a duplicate" }
    // At the client's share a rejected receipt makes room for the next request; the admitted, unread one stays.
    check(receipts.reserve(client, token(), "/api/jobs") == null) { "a rejected receipt makes room under pressure" }
    check(receipts.read(client, rejected).status == 404 && receipts.read(client, clientToken).status == 404)
    println("Master receipt cap checks passed: the master is never refused, read then oldest settled receipts are evicted, unknown and pending kept, evicted IDs stay duplicates")
}
