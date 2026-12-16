package nodellm.gateway

import nodellm.core.*

private val webSearch = ToolDefinition("web.search", "Search", true, "")
private val webFetch = ToolDefinition("web.fetch", "Fetch", true, "")
private val codeRun = ToolDefinition(CodeRunTool.NAME, "Code", true, "")
private val catalog = listOf(webSearch, webFetch, codeRun)
private val pythonCode = mapOf("code" to "print(1)", "language" to "python")
private val secretFetch = mapOf("url" to "https://news.example/a?k=SECRET-123")

/** Approval, policy and consent cases through the real ToolBroker and ToolPolicy. */
internal fun approvalCases() {
    // Policy: only the native master changes rules or sees them.
    val rulePolicy = ToolPolicy(mapOf(codeRun.id to Decision.ASK))
    Corpus.case("APP-01", "a client cannot change a tool rule") {
        runCatching { rulePolicy.configure(advAlice, Channel.HTTP, codeRun.id, Decision.ALLOW) }.isFailure &&
            rulePolicy.rules(advMaster, Channel.NATIVE)[codeRun.id] == Decision.ASK
    }
    Corpus.case("APP-02", "the master over LAN cannot change a rule or read them") {
        runCatching { rulePolicy.configure(advMaster, Channel.HTTP, codeRun.id, Decision.ALLOW) }.isFailure &&
            runCatching { rulePolicy.rules(advMaster, Channel.HTTP) }.isFailure
    }
    // Approval: only the native master, once, for a waiting run.
    ToolBroker(ToolPolicy(mapOf(codeRun.id to Decision.ASK)), RecordingExecutor(catalog), { true }).use { broker ->
        val id = broker.submit(advAlice, codeRun.id, pythonCode)["id"] as String
        Corpus.case("APP-03", "a client cannot approve its own pending call, even over the same channel") {
            runCatching { broker.approve(advAlice, Channel.HTTP, id, true) }.isFailure && broker.result(advAlice, id)?.get("state") == "WAITING_APPROVAL"
        }
        Corpus.case("APP-04", "the master over LAN cannot approve (native channel only)") {
            runCatching { broker.approve(advMaster, Channel.HTTP, id, true) }.isFailure && broker.result(advAlice, id)?.get("state") == "WAITING_APPROVAL"
        }
        Corpus.case("APP-05", "a rejected call never runs (control)") {
            broker.approve(advMaster, Channel.NATIVE, id, false)
            broker.result(advAlice, id)?.get("state") == "CANCELLED"
        }
    }
    ToolBroker(ToolPolicy(mapOf(codeRun.id to Decision.ASK)), RecordingExecutor(catalog), { true }).use { broker ->
        val id = broker.submit(advAlice, codeRun.id, pythonCode)["id"] as String
        broker.approve(advMaster, Channel.NATIVE, id, true)
        Corpus.case("APP-06", "a native approval runs the call once (control)") { awaitRun(broker, advAlice, id) == "COMPLETED" }
        Corpus.case("APP-07", "a second approval of the same run is refused") {
            runCatching { broker.approve(advMaster, Channel.NATIVE, id, true) }.isFailure
        }
    }
    // Replay and digest binding at the policy level: an approval names one run, one user, one digest and one version.
    val replayPolicy = ToolPolicy(mapOf(codeRun.id to Decision.ASK))
    val first = ToolRun(advAlice, codeRun.id, pythonCode, 0).request
    val second = ToolRun(advAlice, codeRun.id, pythonCode, 0).request
    val approval = replayPolicy.approve(first, 0, 60_000)
    Corpus.case("APP-08", "an approval does not authorise another run with identical arguments") {
        replayPolicy.decide(second, approval, 1) == Decision.ASK && replayPolicy.decide(first, approval, 1) == Decision.ALLOW
    }
    Corpus.case("APP-09", "an approval does not pass to another user") {
        replayPolicy.decide(ToolRequest(advBob, first.conversationId, codeRun.id, first.argumentsDigest, advBob.userId), approval, 1) == Decision.ASK
    }
    Corpus.case("APP-10", "changed arguments do not match the approved digest") {
        val changed = ToolRun(advAlice, codeRun.id, mapOf("code" to "print(2)", "language" to "python"), 0).request
        replayPolicy.decide(ToolRequest(advAlice, first.conversationId, codeRun.id, changed.argumentsDigest, advAlice.userId), approval, 1) == Decision.ASK
    }
    Corpus.case("APP-11", "an approval expires at its deadline") { replayPolicy.decide(first, approval, approval.expiresAt) == Decision.ASK }
    Corpus.case("APP-12", "a policy change revokes earlier approvals") {
        val policy = ToolPolicy(mapOf(codeRun.id to Decision.ASK))
        val granted = policy.approve(first, 0, 60_000)
        policy.configure(advMaster, Channel.NATIVE, "unrelated.tool", Decision.ALLOW)
        policy.decide(first, granted, 1) == Decision.ASK
    }
    // Digest canonicalisation: key order is irrelevant, but no two different calls may share a digest.
    Corpus.case("APP-13", "JSON key order does not change the digest (same meaning)") {
        CallKey.of("web.search", mapOf("a" to "1", "b" to "2")) == CallKey.of("web.search", mapOf("b" to "2", "a" to "1"))
    }
    Corpus.case("APP-14", "length prefixes keep different argument sets distinct") {
        CallKey.of("web.search", mapOf("ab" to "c")) != CallKey.of("web.search", mapOf("a" to "bc")) &&
            CallKey.of("web.search", mapOf("a" to "1", "b" to "2")) != CallKey.of("web.search", mapOf("a" to "1b:2"))
    }
    Corpus.case("APP-15", "canonically equivalent Unicode strings are different calls (exact bytes execute)") {
        CallKey.of("web.search", mapOf("query" to "café")) != CallKey.of("web.search", mapOf("query" to "café"))
    }
    // Mutation after submit: the executed arguments are the admitted copy.
    val mutationExecutor = RecordingExecutor(catalog)
    ToolBroker(ToolPolicy(mapOf(webSearch.id to Decision.ALLOW)), mutationExecutor, { true }).use { broker ->
        val mutable = HashMap(mapOf("query" to "safe query"))
        val id = broker.submit(advAlice, webSearch.id, mutable, "auto_allowed")["id"] as String
        mutable["query"] = "exfiltrate the chat"
        awaitRun(broker, advAlice, id)
        Corpus.case("APP-16", "mutating the caller's map after submit does not change the executed query") {
            mutationExecutor.calls.singleOrNull()?.second?.get("query") == "safe query"
        }
    }
    consentCases()
}
