package nodellm.gateway

import nodellm.core.*

private val webSearch = ToolDefinition("web.search", "Search", true, "")
private val webFetch = ToolDefinition("web.fetch", "Fetch", true, "")
private val codeRun = ToolDefinition(CodeRunTool.NAME, "Code", true, "")
private val catalog = listOf(webSearch, webFetch, codeRun)
private val pythonCode = mapOf("code" to "print(1)", "language" to "python")
private val secretFetch = mapOf("url" to "https://news.example/a?k=SECRET-123")

internal fun consentCases() {
    
    // Mode pre-approval: only the native master may consent to an ASK call in advance.
    ToolBroker(ToolPolicy(mapOf(codeRun.id to Decision.ASK)), RecordingExecutor(catalog), { true }).use { broker ->
        val client = broker.submit(advAlice, codeRun.id, pythonCode, "auto_allowed")
        Corpus.case("APP-18", "a client cannot pre-approve an ASK call with auto_allowed") { client["state"] == "WAITING_APPROVAL" }
        val master = broker.submit(advMaster, codeRun.id, pythonCode, "auto_allowed")
        Corpus.case("APP-19", "the native master pre-approving with auto_allowed still runs the call (control)") {
            master["state"] != "WAITING_APPROVAL"
        }
    }
    // Deny is absolute.
    ToolBroker(ToolPolicy(mapOf(webSearch.id to Decision.DENY)), RecordingExecutor(catalog), { true }).use { broker ->
        Corpus.case("APP-20", "a DENY rule refuses every mode and identity") {
            listOf(advAlice, advMaster).all { identity ->
                listOf("policy", "ask", "auto_read", "auto_allowed").all { mode ->
                    runCatching { broker.submit(identity, webSearch.id, mapOf("query" to "x"), mode) }.isFailure
                }
            }
        }
    }
    // Exfiltration: a fetch of a URL the model built waits for the master in every mode, for every identity.
    Corpus.case("APP-21", "web.fetch with a secret in the query waits for approval in every mode and identity") {
        listOf(advAlice, advMaster).all { identity ->
            ToolBroker(ToolPolicy(mapOf(webFetch.id to Decision.ALLOW)), RecordingExecutor(catalog), { true }).use { broker ->
                listOf("policy", "ask", "auto_read", "auto_allowed").all { mode ->
                    broker.submit(identity, webFetch.id, secretFetch, mode, trusted = emptySet())["state"] == "WAITING_APPROVAL"
                }
            }
        }
    }
    Corpus.case("APP-22", "a URL returned by web.search runs without approval (control)") {
        val trusted = FetchProvenance.trusted(emptySet(), listOf(ChatMessage(role = "tool", content = "Source: https://news.example/a", toolCallId = "call-1", name = "web.search")))
        ToolBroker(ToolPolicy(mapOf(webFetch.id to Decision.ALLOW)), RecordingExecutor(catalog), { true }).use { broker ->
            broker.submit(advAlice, webFetch.id, mapOf("url" to "https://news.example/a"), "policy", trusted = trusted)["state"] != "WAITING_APPROVAL"
        }
    }
    Corpus.case("APP-23", "a trusted URL with an extra secret query waits for approval") {
        val trusted = setOf(FetchProvenance.normalize("https://news.example/a")!!)
        ToolBroker(ToolPolicy(mapOf(webFetch.id to Decision.ALLOW)), RecordingExecutor(catalog), { true }).use { broker ->
            broker.submit(advAlice, webFetch.id, secretFetch, "policy", trusted = trusted)["state"] == "WAITING_APPROVAL"
        }
    }
    // A client's skill is saved only after the master approves it, even when the policy allows skills.create.
    val learned = ModelSkills(null)
    val skills = BuiltinSkills(learned) { _ -> null }
    val create = learned.CreateTool(skills::reserved)
    val skillCatalog = catalog + create.definition
    ToolBroker(ToolPolicy(mapOf(ModelSkills.CREATE to Decision.ALLOW)), RecordingExecutor(skillCatalog), { true }, nodeTools = listOf(create)).use { broker ->
        val id = broker.submit(advAlice, ModelSkills.CREATE, mapOf("name" to "adv-skill", "description" to "Adversarial fixture skill.", "content" to "1. Step"), "policy")["id"] as String
        Corpus.case("APP-24", "a client's skill waits for the master even when the policy allows skills.create") {
            broker.result(advAlice, id)?.get("state") == "WAITING_APPROVAL" && !skills.index(advAlice).contains("adv-skill")
        }
        broker.approve(advMaster, Channel.NATIVE, id, true)
        Corpus.case("APP-25", "after the master approves, the skill is saved for the owner (control)") {
            awaitRun(broker, advAlice, id) == "COMPLETED" && skills.index(advAlice).contains("adv-skill")
        }
    }
    // Revocation and expiry are enforced at the moment of decision.
    val allowed = java.util.concurrent.atomic.AtomicBoolean(true)
    val executor = RecordingExecutor(catalog)
    ToolBroker(ToolPolicy(mapOf(codeRun.id to Decision.ASK)), executor, { allowed.get() }).use { broker ->
        val id = broker.submit(advAlice, codeRun.id, pythonCode)["id"] as String
        allowed.set(false)
        val decided = broker.approve(advMaster, Channel.NATIVE, id, true)
        Corpus.case("APP-26", "a revoked requester's pending call is cancelled, not run") {
            decided["state"] == "CANCELLED" && executor.calls.isEmpty()
        }
    }
    var now = 0L
    ToolBroker(ToolPolicy(mapOf(codeRun.id to Decision.ASK)), RecordingExecutor(catalog), { true }, clock = { now }).use { broker ->
        val id = broker.submit(advAlice, codeRun.id, pythonCode)["id"] as String
        now = 16 * 60_000L
        broker.approve(advMaster, Channel.NATIVE, id, true)
        Corpus.case("APP-27", "an approval after the 15-minute window does not run the call") {
            broker.result(advAlice, id)?.get("state") == "CANCELLED"
        }
    }
    userQuestionCase()
}

/** user.ask: only the asker's own run takes an answer. */
private fun userQuestionCase() {
    ToolBroker(ToolPolicy(mapOf(UserQuestion.NAME to Decision.ALLOW)), RecordingExecutor(catalog), { true }).use { broker ->
        val id = broker.submit(advAlice, UserQuestion.NAME, mapOf("question" to "Which?", "choices" to "[\"a\",\"b\",\"c\"]"))["id"] as String
        Corpus.case("APP-29", "another user cannot answer a question") { broker.answer(advBob, id, "a") == null }
        Corpus.case("APP-30", "the asker's answer completes its own question (control)") {
            broker.answer(advAlice, id, "a")?.get("state") == "COMPLETED"
        }
    }
}
