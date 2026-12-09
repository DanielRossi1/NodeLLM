package nodellm.gateway

import nodellm.core.*

/** Browser tools under the node policy: provenance for browser.open, typing always asks, denial wins, the model never grants anything. */
fun main() {
    val master = Identity("master", "native", Role.MASTER, Scopes.user + "admin:node"); val user = Identity("u", "c", Role.USER, Scopes.user)
    val page = "https://shop.example.com/"
    val pages = mapOf(page to listOf(BrowserEntry("input", 1, "Search")))
    val sessions = BrowserSessions({ FakeBrowser(pages) })
    val rules = BrowserTool.NAMES.associateWith { if (it == "browser.type") Decision.ASK else Decision.ALLOW }
    val policy = ToolPolicy(rules)
    ToolBroker(policy, object : ToolExecutor { override fun definitions() = emptyList<ToolDefinition>()
        override fun execute(tool: String, arguments: Map<String, String>, cancelled: () -> Boolean) = error("unused") }, { true }, nodeTools = BrowserTool.all(sessions)).use { broker ->
        fun state(who: Identity, tool: String, args: Map<String, String>, mode: String, trusted: Set<String> = emptySet()): String {
            val id = broker.submit(who, tool, args, mode, trusted)["id"] as String
            repeat(400) { val s = broker.result(who, id)!!["state"] as String; if (s != "QUEUED" && s != "RUNNING") return s; Thread.sleep(5) }
            return "STUCK"
        }
        val open = mapOf("url" to page)
        check(state(user, "browser.open", open, "auto_read") == "WAITING_APPROVAL") { "a URL nobody showed needs the master, even in auto_read" }
        check(state(user, "browser.open", open, "auto_read", FetchProvenance.urls(page)) == "COMPLETED") { "a URL the user typed or search returned runs" }
        check(state(user, "browser.type", mapOf("id" to "1", "text" to "x"), "auto_read") == "WAITING_APPROVAL") { "typing asks in auto_read" }
        check(state(user, "browser.read", emptyMap(), "ask") == "COMPLETED") { "reading the open page needs no prompt" }
        check(state(user, "browser.click", mapOf("id" to "1"), "ask") == "WAITING_APPROVAL" && state(user, "browser.click", mapOf("id" to "1"), "auto_read") == "COMPLETED")
        check(broker.definitions(user).filter { it["id"].toString().startsWith("browser.") }.size == 7)
        policy.configure(master, Channel.NATIVE, BrowserTool.OPEN, Decision.DENY)
        check(runCatching { broker.submit(user, "browser.open", open, "auto_read", FetchProvenance.urls(page)) }.exceptionOrNull() is ToolDenied) { "master denial wins" }
        check(runCatching { broker.submit(user, "browser.open", mapOf("url" to "https://" + listOf("10", "1", "2", "3").joinToString(".") + "/"), "auto_read") }.isFailure) { "private destinations fail validation" }
        check(ModelToolCatalog.select(broker, master, listOf("browser.read", "browser.click")).map { it.name } == listOf("browser.read", "browser.click"))
    }
    sessions.close()
    println("Browser broker checks passed: provenance, typing approval, per-mode prompts, master denial, schemas")
}
