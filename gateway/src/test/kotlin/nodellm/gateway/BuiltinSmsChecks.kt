package nodellm.gateway

import com.google.gson.JsonObject
import nodellm.core.*

private fun arguments(vararg pairs: Pair<String, Any>): JsonObject = argumentsWith(*pairs)

/** Host check: sms_draft through the built-in connection with a fake messaging app and a fake Contacts source, and no phone. */
fun main() {
    val services = FakeServices()
    val tools = services.tools()
    val tool = tools.find("sms_draft")!!
    check(tool.service == BuiltinService.SMS && BuiltinService.SMS.wireName == "sms" && BuiltinService.entries.last() == BuiltinService.SMS) { "sms is its own service, appended last" }
    check(tool.description.length <= 200 && tool.description.contains("Use ") && tool.description.contains("Not ") && tool.description.contains("approves each call") && tool.description.contains("presses Send")) { "description says use, not-for, approval and Send" }
    check(tool.schema.getAsJsonArray("required").map { it.asString } == listOf("to", "body")) { "to and body are required" }

    // Switch off: not listed, nothing opens.
    val off = BuiltinConnection(tools)
    check(off.tools().none { it.name == "sms_draft" }) { "an off sms tool is not listed" }
    check(off.call("sms_draft", arguments("to" to "+39 333 123 4567", "body" to "hi")) == (BuiltinService.SMS.offText to true)) { "off text answers" }
    check(services.sms.drafts.isEmpty()) { "an off service opens nothing" }

    // Switch on: a number is validated loosely, normalised, and the result names the redacted number, not the text.
    val on = BuiltinConnection(tools, setOf(BuiltinService.SMS))
    check(on.tools().any { it.name == "sms_draft" }) { "an on sms tool is listed" }
    val sent = on.call("sms_draft", arguments("to" to " +39 333-123 4567 ", "body" to "Running late, secret plan"))
    check(sent.second == false && sent.first == "Opened Messages with a draft to ***67; the person must press Send. NodeLLM did not send anything and cannot tell whether it is sent.") { "result: ${sent.first}" }
    check(services.sms.drafts.last() == ("+393331234567" to "Running late, secret plan")) { "the normalised number and the text reach the source" }
    check(!sent.first.contains("secret") && !sent.first.contains("333")) { "the result repeats neither the text nor the number" }
    check(SmsBridge.redact("+39 333 123 4567") == "***67" && SmsBridge.redact("12") == "***") { "redaction keeps at most two digits" }

    val before = services.sms.drafts.size
    val refusals = mapOf(
        arguments("body" to "x") to "to must be text",
        arguments("to" to "123") to "body must be text",
        arguments("to" to "12", "body" to "x") to "to must be a phone number of 3 to 20 digits (digits, a leading +, spaces and dashes), or a contact name",
        arguments("to" to "1".repeat(21), "body" to "x") to "to must be a phone number of 3 to 20 digits (digits, a leading +, spaces and dashes), or a contact name",
        arguments("to" to "12+345", "body" to "x") to "to must be a phone number of 3 to 20 digits (digits, a leading +, spaces and dashes), or a contact name",
        arguments("to" to "+ - ", "body" to "x") to "to must be a phone number of 3 to 20 digits (digits, a leading +, spaces and dashes), or a contact name",
        arguments("to" to "   ", "body" to "x") to "to must not be blank",
        arguments("to" to "123456", "body" to "  ") to "body must not be blank",
        arguments("to" to "123456", "body" to "b".repeat(1001)) to "body is longer than 1000 characters",
    )
    for ((args, message) in refusals) {
        val answer = on.call("sms_draft", args)
        check(answer == (message to true)) { "sms_draft refused with '$message', got '${answer.first}'" }
    }
    check(services.sms.drafts.size == before) { "refused drafts never reach the messaging app" }
    check(on.call("sms_draft", arguments("to" to "123", "body" to "b".repeat(1000))).second == false) { "1000 characters and 3 digits are allowed" }

    // A name needs the Contacts switch; with it, one contact with a number resolves, and ambiguity or no number is explained.
    val noContacts = on.call("sms_draft", arguments("to" to "Anna", "body" to "hi"))
    check(noContacts.second && noContacts.first.contains("Contacts is off") && services.contacts.reads == 0) { "a name with Contacts off is refused without a lookup: ${noContacts.first}" }
    tools.switches.switchedOn = { setOf(BuiltinService.SMS, BuiltinService.CONTACTS) }
    services.contacts.contacts = listOf(Contact("Anna Rossi", listOf("n/a", "+39 347 000 1111", "02 123456"), emptyList()))
    val named = on.call("sms_draft", arguments("to" to "Anna", "body" to "Ciao"))
    check(!named.second && named.first.startsWith("Opened Messages with a draft to Anna Rossi; the person must press Send.") && !named.first.contains("347")) { "a contact resolves by name: ${named.first}" }
    check(services.sms.drafts.last() == ("+393470001111" to "Ciao")) { "the first valid number of the contact is used" }
    services.contacts.contacts = listOf(Contact("Anna Rossi", listOf("+39 347 000 1111"), emptyList()), Contact("Anna Bianchi", listOf("+39 348 000 2222"), emptyList()))
    check(on.call("sms_draft", arguments("to" to "Anna", "body" to "x")) == ("More than one contact matches \"Anna\": Anna Rossi, Anna Bianchi. Use the full name or a phone number." to true)) { "ambiguity is explained" }
    services.contacts.contacts = listOf(Contact("Anna Rossi", emptyList(), listOf("a@b.c")))
    check(on.call("sms_draft", arguments("to" to "Anna", "body" to "x")) == ("No contact matching \"Anna\" has a phone number. Give a phone number instead." to true)) { "no number is explained" }
    services.contacts.contacts = emptyList()
    check(on.call("sms_draft", arguments("to" to "Zed", "body" to "x")).first.startsWith("No contact matching \"Zed\"")) { "no match is explained" }
    services.contacts.denied = true
    check(on.call("sms_draft", arguments("to" to "Anna", "body" to "x")) == ("Android permission not granted." to true)) { "a revoked Contacts permission is reported" }
    services.contacts.denied = false
    val afterContacts = services.sms.drafts.size
    check(on.call("sms_draft", arguments("to" to "0612345678", "body" to "x")).second == false) { "a number never needs Contacts" }
    check(services.sms.drafts.size == afterContacts + 1) { "a plain number opens a draft" }

    // Actionable platform errors.
    services.sms.unavailable = true
    check(on.call("sms_draft", arguments("to" to "0612345678", "body" to "x")) == ("Open NodeLLM on the phone to write a message." to true)) { "a hidden app is reported" }
    services.sms.unavailable = false
    services.sms.denied = true
    check(on.call("sms_draft", arguments("to" to "0612345678", "body" to "x")) == ("Android permission not granted." to true)) { "a denied source is reported" }
    services.sms.denied = false
    check(BuiltinConnection(BuiltinTools.standard({ 0L }), setOf(BuiltinService.SMS)).call("sms_draft", arguments("to" to "0612345678", "body" to "x")).second) { "a platform without the source says so" }

    // Consent: through the registry the call is ASK, never pre-approved by "auto-approve allowed actions", and only a master mark skips the prompt.
    val directory = java.nio.file.Files.createTempDirectory("sms-consent").toFile()
    val registryServices = FakeServices(permissions = FakePermissions(BuiltinService.SMS, BuiltinService.CONTACTS))
    val servers = McpServers(directory, McpMemoryVault(), { 0L }, registryServices.tools()) { _, _, _ -> error("no external server in this check") }
    check("sms_draft" in servers.sensitiveTools() && servers.isSensitive("builtin", "sms_draft")) { "sms_draft is a sensitive built-in: no blanket auto approval" }
    check(servers.setBuiltinService(BuiltinService.SMS, true) == SwitchChange.CHANGED && servers.setBuiltinService(BuiltinService.CONTACTS, true) == SwitchChange.CHANGED) { "the switches turn on" }
    registryServices.contacts.contacts = listOf(Contact("Anna Rossi", listOf("+39 347 000 1111"), emptyList()))
    val viaRegistry = servers.call("builtin", "sms_draft", arguments("to" to "Anna", "body" to "Ciao"))
    check(!viaRegistry.second && registryServices.sms.drafts.single() == ("+393470001111" to "Ciao")) { "the registry binds the Contacts switch to the tool: ${viaRegistry.first}" }
    servers.setBuiltinService(BuiltinService.CONTACTS, false)
    check(servers.call("builtin", "sms_draft", arguments("to" to "Anna", "body" to "Ciao")).first.contains("Contacts is off")) { "turning Contacts off stops name lookups" }
    servers.setBuiltinService(BuiltinService.SMS, false)
    check(servers.call("builtin", "sms_draft", arguments("to" to "0612345678", "body" to "x")) == (BuiltinService.SMS.offText to true) && registryServices.sms.drafts.size == 1) { "switching sms off refuses calls" }

    val master = Identity("master", "native", Role.MASTER, Scopes.user)
    val ask = ToolPolicy(mapOf("mcp.call" to Decision.ASK))
    fun run(mode: String) = ToolRun(master, "mcp.call", mapOf("server" to "builtin", "tool" to "sms_draft", "arguments" to "{}"), 1000, mode)
    val sensitive: (ToolRun) -> Boolean = { servers.isSensitive(it.arguments["server"].orEmpty(), it.arguments["tool"].orEmpty()) }
    val marked: (ToolRun) -> Boolean = { servers.autoApproves(it.arguments["server"].orEmpty(), it.arguments["tool"].orEmpty()) }
    for (mode in listOf("policy", "auto_allowed", "auto_read")) {
        val unmarked = run(mode)
        ToolConsent.admit(unmarked, ask, 1000, marked, sensitive)
        check(unmarked.state == "WAITING_APPROVAL" && !unmarked.standingApproval) { "an unmarked sms_draft waits for the master in mode $mode" }
    }
    check(runCatching { servers.setToolAutoApprove("builtin", "sms_draft", true) }.exceptionOrNull() is IllegalArgumentException) { "sms_draft cannot be marked" }
    check(!servers.autoApproves("builtin", "sms_draft")) { "the master's settings never cover sms_draft" }
    val markedRun = run("auto_allowed")
    ToolConsent.admit(markedRun, ask, 1000, marked, sensitive)
    check(markedRun.state == "WAITING_APPROVAL" && !markedRun.standingApproval) { "sms_draft always waits for the master, even in auto_allowed" }
    val deny = ToolPolicy(mapOf("mcp.call" to Decision.DENY))
    check(runCatching { ToolConsent.admit(run("policy"), deny, 1000, marked, sensitive) }.isFailure) { "DENY blocks sms_draft" }

    println("SMS checks passed: separate SMS switch (off by default), draft-only wording, number validation and redaction, Contacts resolution with fakes, refusals never opened, actionable errors, sensitive ASK consent")
}
