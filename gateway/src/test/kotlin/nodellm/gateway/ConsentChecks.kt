package nodellm.gateway

import nodellm.core.*

fun main() {
    val master = Identity("master","native",Role.MASTER,Scopes.user)
    val client = master.copy(userId="client",clientId="key",role=Role.USER)
    for (mode in listOf("ask","auto_read","auto_allowed")) for (decision in Decision.entries) for (identity in listOf(master,client)) {
        for (tool in listOf("web.search","code.run")) {
            val policy = ToolPolicy(mapOf(tool to decision))
            val run = ToolRun(identity,tool,mapOf("input" to "fixed arguments"),1000,mode)
            val admitted = runCatching { ToolConsent.admit(run,policy,1000) }
            if (decision == Decision.DENY) { check(admitted.isFailure); continue }
            admitted.getOrThrow()
            val auto = mode == "auto_allowed" || mode == "auto_read" && tool == "web.search"
            val queued = auto && (decision == Decision.ALLOW || identity.role == Role.MASTER)
            check((run.state == "QUEUED") == queued) { "$identity $mode $decision $tool" }
            check(ToolConsent.permits(run,policy,1001) == queued)
            if (!queued) { ToolConsent.approve(run,policy,1002); check(ToolConsent.permits(run,policy,1003)) }
            policy.configure(master,Channel.NATIVE,tool,Decision.DENY)
            check(!ToolConsent.permits(run,policy,1004))
        }
    }
    val root = java.io.File("build/private-conversation-tests").apply { deleteRecursively(); mkdirs() }
    ConversationFixture(store=ConversationStore(root)).use { fixture ->
        fixture.answer = { _, _ -> "private answer" }
        val request = GenerationRequest(listOf(ChatMessage("user","private prompt")),"fixture",GenerationParameters())
        val id = fixture.conversations.submit(fixture.first,request,emptyList(),retained=false)["id"] as String
        check(fixture.terminal(id)["state"].asString == "COMPLETED")
        check(fixture.conversations.previous(fixture.first,id).last().content == "private answer")
        check(ConversationStore(root).list(fixture.first.userId).isEmpty())
    }
    println("Consent checks passed: all role/mode/policy combinations, immutable one-time approval, policy revocation, history-disabled runs stay off disk")
}
