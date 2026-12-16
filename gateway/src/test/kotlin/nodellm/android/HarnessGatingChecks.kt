package nodellm.android

import java.time.ZoneId
import java.time.ZonedDateTime
import nodellm.core.*
import nodellm.gateway.NativePrompt

/**
 * The default system text names only the capabilities this turn offers. The prefix is byte-stable for one tool set (any order),
 * changes when the set changes, and the prefix snapshot kind follows the same set so an incompatible snapshot is never reused.
 */
fun main() {
    val now = ZonedDateTime.of(2026, 12, 14, 9, 0, 0, 0, ZoneId.of("Europe/Rome"))
    fun tool(name: String) = ModelTool(name, "Tool $name.", "argument", "Argument.")
    val chat = listOf(tool("skills.read"), tool("user.ask"), tool("math.calc"))
    fun system(tools: List<ModelTool>, skillContext: String = "", harness: String = NodeInstructions.HARNESS): String {
        val turn = listOf(ChatMessage("user", "Ciao"))
        val parameters = GenerationParameters(tools = tools, skillContext = skillContext)
        return NativePrompt("", parameters, now = now, turnMessages = turn, harnessPrompt = harness).encode(turn).second.first().toString(Charsets.UTF_8)
    }
    val defaultChat = system(chat)
    for (block in listOf("Web sources:", "Code:", "Data:", "Documents:", "Charts and diagrams:", "Project files:", "skills.create:", "Listed skills")) {
        check(!defaultChat.contains(block)) { "default chat omits the block: $block" }
    }
    check(defaultChat.contains("Choose the first action this way.") && defaultChat.contains("Writing style:") && defaultChat.startsWith("You are NodeLLM")) { "identity, rubric and writing style are always present" }
    check(defaultChat.indexOf("Choose the first action") < defaultChat.indexOf("Writing style:")) { "the writing style comes last in the harness" }
    check(system(chat) == defaultChat && system(chat.reversed()) == defaultChat) { "the same tool set gives the same prefix bytes, in any order" }
    check(system(chat + tool("web.search")).contains("Web sources:") && system(chat + tool("web.search")) != defaultChat) { "web offered: web block and a different prefix" }
    check(system(chat + tool("code.run")).contains("Code:") && !system(chat + tool("code.run")).contains("Web sources:")) { "code offered: code block only" }
    check(system(chat + tool("chart.create")).contains("Charts and diagrams:") && system(chat + tool("data.csv")).contains("Data:")) { "charts and data blocks follow their tools" }
    val listedSkills = NodeInstructions.SKILLS_INDEX_HEADER + "\n- Guide: a guide."
    val withCharts = system(chat + tool("chart.create"), skillContext = listedSkills)
    check(withCharts.indexOf("Listed skills are procedural guides") < withCharts.indexOf("Charts and diagrams:")) { "the optional chart block comes after the default blocks" }
    check(system(chat, skillContext = "${NodeInstructions.SKILLS_INDEX_HEADER}\n- Guide: a guide.").contains("Listed skills are procedural guides")) { "skills block only with a listed index" }
    check(!system(chat, skillContext = "unrelated").contains("Listed skills are procedural guides")) { "no skills block without an index" }
    check(system(chat, harness = "CUSTOM HARNESS").startsWith("CUSTOM HARNESS")) { "a master's saved harness is sent as saved" }
    check(defaultChat.length < NodeInstructions.HARNESS.length) { "gated text is shorter than the all-tools text" }
    check(PrefixSignature.kindOf(chat) == PrefixSignature.CHAT && PrefixSignature.kindOf(chat.reversed()) == PrefixSignature.CHAT) { "the default chat set is the chat kind" }
    check(PrefixSignature.kindOf(chat + tool("skills.create")) != PrefixSignature.CHAT) { "adding skills.create is another kind" }
    check(PrefixSignature.kindOf(chat + tool("web.search")) != PrefixSignature.kindOf(chat)) { "adding web is another kind" }
    check(PrefixSignature.kindOf(listOf(tool("skills.read"))) != PrefixSignature.CHAT && PrefixSignature.kindOf(emptyList()) != PrefixSignature.CHAT) { "a subset or no tools is not the chat kind" }
    val encoded = PrefixSignature.of(GenerationParameters(tools = chat, cacheOwner = "owner"), 1).encode()
    check(FieldCodec.decode(encoded)[0] == "prefix-signature-7") { "the snapshot version changed with the prompt text" }
    val diagnostic = NativePrompt("", GenerationParameters(tools = chat, thinkingEffort = "low"), now = now, turnMessages = listOf(ChatMessage("user", "PRIVATE TEXT"))).diagnostic
    check(diagnostic.contains("tools=skills.read,user.ask,math.calc") && !diagnostic.contains("PRIVATE")) { "diagnostic lists tool names only: $diagnostic" }
    // A block names only the tools this turn offers: one project tool does not name the others, one chart tool does not name the diagram tool.
    check(!system(chat + tool("project.list_files")).let { it.contains("project.read_file") || it.contains("project.write_file") }) { "a listing-only project block names no other project tool" }
    check(!system(chat + tool("chart.create")).contains("diagram.create")) { "a chart-only chat does not name diagram.create" }
    check(system(chat + tool("browser.open")).contains("Web sources:") && system(chat + tool("web.images")).contains("Web sources:")) { "browser and image tools get the web-source block" }
    println("Harness gating checks passed: blocks follow the offered tools, prefix bytes and snapshot kind follow the tool set")
}
