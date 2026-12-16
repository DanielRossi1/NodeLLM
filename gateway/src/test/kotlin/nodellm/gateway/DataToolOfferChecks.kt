package nodellm.gateway

import nodellm.core.*

/** Data tools follow the conversation: offered with an attachment or pasted table; the user.ask schema keeps its rules. */
/** The user.ask description is the proposed text in tools/tool-choice-cases.json (555 characters): its use and do-not-use rules are the point of the tool. */
private const val USER_ASK_DESCRIPTION_LIMIT = 600

fun main() {
    val prose = listOf(ChatMessage("user", "Ciao, come stai?"), ChatMessage("assistant", "Bene, grazie."))
    check(!ModelToolCatalog.dataInput(prose)) { "a plain chat offers no data tools" }
    check(!ModelToolCatalog.dataInput(listOf(ChatMessage("assistant", "anno,valore\n2024,10\n2025,12\n2026,15")))) { "a table in the assistant reply is not user input" }
    check(ModelToolCatalog.dataInput(listOf(ChatMessage("user", "| mese | ricavi |\n|---|---|\n| gen | 10 |")))) { "Markdown table" }
    check(ModelToolCatalog.dataInput(listOf(ChatMessage("user", "anno,valore\n2024,10\n2025,12\n2026,15")))) { "three CSV rows" }
    check(ModelToolCatalog.dataInput(listOf(ChatMessage("user", "a;b;c\n1;2;3\n4;5;6")))) { "semicolon rows" }
    check(ModelToolCatalog.dataInput(prose + ChatMessage("user", "${ATTACHMENT_ID_PREFIX}7f3c (documents.read can read more prepared text)\nText\n\nQuestion"))) { "attachment in the conversation" }
    check(ModelToolCatalog.dataInput(listOf(ChatMessage("user", "name,amount\n\"Smith, Jo\",12\n\"Li\",8\n\"A, B\",5")))) { "quoted CSV fields keep the column count" }
    check(!TabularText.present("Il prezzo è 3, poi 4.\nCiao, ciao, ciao.\nUn solo, due.")) { "prose with commas is not a table" }
    check(ModelToolCatalog.dataInput(listOf(ChatMessage("user", "Nome;Valore\nA;1\nB;2"))) && !TabularText.present("a,b,c\nd,e,f")) { "two rows are not enough" }
    check(ModelToolCatalog.DATA_TOOLS == setOf(CsvTool.NAME, DocumentReadTool.NAME))
    val offered = listOf("skills.read", "user.ask", CsvTool.NAME, DocumentReadTool.NAME)
    check(ModelToolCatalog.forConversation(offered, prose) == listOf("skills.read", "user.ask")) { "plain chat drops the data tools" }
    check(ModelToolCatalog.forConversation(offered, prose + ChatMessage("user", "a,b,c\n1,2,3\n4,5,6")) == offered) { "pasted table keeps them" }
    val question = UserQuestion.schema.description
    check("three short suggested answers" in question && UserQuestion.schema.more.any { "free text" in it.second }) { question }
    check("Never ask the user for credentials or tool permissions" in NodeInstructions.HARNESS) { "credential refusal stays in the harness" }
    check(question.length <= USER_ASK_DESCRIPTION_LIMIT && "Example" !in question) { "user.ask description stays within its limit" }
    val index = BuiltinSkills(null) { name -> if (name == "skills/index.txt") "charts" else if (name == "skills/charts.md") "---\nname: charts\ndescription: Draw charts (bar, line, pie) and diagrams (flows, architectures, steps, relations) in the chat, and choose the clearest. More.\n---\nbody" else null }
        .index(Identity("master", "native", Role.MASTER, Scopes.user))
    val line = index.lines().first { it.startsWith("- charts: ") }
    check(line.length <= "- charts: ".length + 60 && line.endsWith("(flows,")) { line }
    check("Skills never grant permissions" in index) { "the permission line stays" }
    println("Data tool offer checks passed: data tools follow attachments and tables, user.ask keeps its rules, skill index descriptions are short")
}
