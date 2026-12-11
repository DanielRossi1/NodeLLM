package nodellm.core

private val master = Identity("master", "native", Role.MASTER, emptySet())
private fun user(id: String, client: String = id) = Identity(id, client, Role.USER,
    setOf("inference:submit", "jobs:read", "jobs:cancel", "tool:web.search"))
private fun rejects(action: () -> Unit) {
    check(runCatching(action).isFailure) { "Expected rejection" }
}

fun main() {
    val levels = mapOf("premium" to PriorityLevel.HIGH)
    val policy = QueuePolicy(clientLevel = { levels[it] ?: PriorityLevel.NORMAL })
    rejects { policy.configure(master, Channel.HTTP, endpoint = "chat", level = PriorityLevel.HIGH) }
    rejects { policy.configure(user("a"), Channel.NATIVE, endpoint = "chat", level = PriorityLevel.HIGH) }
    rejects { policy.configure(master, Channel.NATIVE, endpoint = "unknown", level = PriorityLevel.HIGH) }
    policy.configure(master, Channel.NATIVE, endpoint = "chat", level = PriorityLevel.NORMAL)
    policy.configure(master, Channel.NATIVE, endpoint = "chat.completions", level = PriorityLevel.LOW)
    var time = 0L
    val queue = PriorityScheduler(policy, QueueLimits(8, 3, 10, 20, 2, 50)) { time }
    val old = queue.submit(user("a"), "chat.completions")
    time = 1
    val first = queue.submit(user("b", "premium"), "chat")
    val second = queue.submit(user("c", "premium"), "chat")
    check(queue.next()?.id == first.id)
    check(queue.next() == null)
    check(queue.owned(user("a"), first.id) == null)
    check(!queue.cancel(user("a"), first.id))
    check(queue.cancel(user("b", "premium"), first.id))
    check(queue.next() == null) // Cancelled worker still owns accelerator.
    queue.finish(first.id, true)
    check(queue.owned(user("b"), first.id)?.state == JobState.CANCELLED)
    check(queue.next()?.id == second.id)
    queue.finish(second.id, true)
    time = 3_000
    queue.submit(user("d", "premium"), "chat")
    check(queue.next()?.id == old.id) // Bounded aging still overtakes a fresh higher level.
    queue.finish(old.id, true)

    val quota = PriorityScheduler(policy, QueueLimits(4, 1, 10, 6, 1)) { time }
    val active = quota.submit(user("a", "key1"), "chat")
    quota.next()
    rejects { quota.submit(user("a", "key2"), "chat") }
    quota.cancel(user("a"), active.id)
    rejects { quota.submit(user("a", "key2"), "chat") }
    quota.finish(active.id, false)
    quota.submit(user("a", "key2"), "chat")
    quota.submit(user("b"), "chat")
    quota.submit(user("c"), "chat")
    quota.submit(user("d"), "chat")
    rejects { quota.submit(user("e"), "chat") }
    rejects { quota.submit(Identity("x", "x", Role.USER, emptySet()), "chat") }
    rejects { QueueLimits(agingMillis = 0) }
    rejects { GenerationParameters(temperature = Double.NaN) }

    val tools = ToolPolicy()
    val request = ToolRequest(user("a"), "conversation", "web.search", "digest", "a")
    check(tools.decide(request, now = 0) == Decision.DENY)
    rejects { tools.configure(master, Channel.HTTP, "web.search", Decision.ALLOW) }
    tools.configure(master, Channel.NATIVE, "web.search", Decision.ASK)
    check(tools.decide(request, now = 0) == Decision.ASK)
    check(tools.decide(request.copy(identity = user("a").copy(scopes = setOf("inference:submit"))), now = 0) == Decision.ASK) { "no per-tool scope is minted or required" }
    val approval = tools.approve(request, 0, 100)
    check(tools.decide(request, approval, 50) == Decision.ALLOW)
    check(tools.decide(request, approval, 100) == Decision.ASK)
    check(tools.decide(request.copy(argumentsDigest = "changed"), approval, 50) == Decision.ASK)
    check(tools.decide(request.copy(identity = user("a", "other")), approval, 50) == Decision.ASK)
    check(tools.decide(request.copy(resourceOwner = "b"), approval, 50) == Decision.DENY)
    tools.configure(master, Channel.NATIVE, "web.search", Decision.DENY)
    check(tools.decide(request, approval, 50) == Decision.DENY)
    tools.configure(master, Channel.NATIVE, "web.search", Decision.ASK)
    check(tools.decide(request, approval, 50) == Decision.ASK)
    var savedRules = emptyMap<String, Decision>()
    val persistentTools = ToolPolicy(persist = { savedRules = it })
    rejects { persistentTools.configure(master, Channel.HTTP, "web.search", Decision.ALLOW) }
    check(savedRules.isEmpty())
    persistentTools.configure(master, Channel.NATIVE, "web.search", Decision.ASK)
    check(ToolPolicy(savedRules).decide(request, now = 0) == Decision.ASK)
    val brokenTools = ToolPolicy(savedRules) { error("Storage failed") }
    val pendingApproval = brokenTools.approve(request, 0, 100)
    rejects { brokenTools.configure(master, Channel.NATIVE, "web.search", Decision.DENY) }
    check(brokenTools.decide(request, pendingApproval, 50) == Decision.ALLOW)
    val keys = KeyRegistry()
    rejects { keys.issue(master, Channel.HTTP, "a", setOf("jobs:read")) }
    val issued = keys.issue(master, Channel.NATIVE, "a", setOf("jobs:read"))
    check(keys.authenticate(issued.secret)?.role == Role.USER)
    check(keys.authenticate(issued.secret)?.userId?.length == 36 && keys.details(master, Channel.NATIVE).single().second.label == "a")
    check(keys.authenticate(issued.secret + "x") == null)
    rejects { keys.revoke(user("a"), Channel.NATIVE, issued.id) }
    keys.revoke(master, Channel.NATIVE, issued.id)
    check(keys.authenticate(issued.secret) == null)
    println("Core checks passed: authorization, approvals, revocation, priority, aging, quotas, cancellation")
}
