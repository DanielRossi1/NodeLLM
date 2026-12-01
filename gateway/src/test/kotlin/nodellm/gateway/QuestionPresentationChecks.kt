package nodellm.gateway

import nodellm.core.*

fun main() {
    val observed = "Perfetto. Ecco i suggerimenti:\n- Tabelle\n- Graph\n- PDF\n\nQuale preferisci?\n\n```json\n[\"Tabelle\",\"Graph\",\"PDF\"]\n```\nDopo procedo."
    check(UserQuestion.choices(QuestionPresentation.parse(observed)!!.arguments) == listOf("Tabelle", "Graph", "PDF"))
    val missing = "Per disegnare un grafico, ho bisogno dei dati (importi per gennaio, febbraio e marzo).\n\nPuoi fornirmi i numeri direttamente qui."
    check(QuestionPresentation.parse(missing) == null)
    check(UserQuestion.choices(QuestionPresentation.parse(missing, true)!!.arguments).size == 3)
    val numbered="1. **Tabelle strutturate** — dati in tabelle\n2. **Paragrafi** — testo organizzato\n3. **Sintesi breve** — riassunto\n\nVuoi che proceda con una delle opzioni?"
    check(UserQuestion.choices(QuestionPresentation.parse(numbered)!!.arguments).first()=="Tabelle strutturate — dati in tabelle")
    check(QuestionPresentation.parse(numbered.replace("2. **", "1. **"))==null)
    check(QuestionPresentation.parse("Per disegnare il grafico, avrei bisogno dei valori numerici.",true)!=null)
    check(QuestionPresentation.parse("```python\n# I need values\n```",true)==null)
    for (request in listOf("Please provide the data.", "Could you provide the values?", "I need the numbers.", "Puoi fornirmi i valori?", "Provide the monthly values."))
        check(QuestionPresentation.parse(request,true)!=null) { request }
    for (answer in listOf("I can provide the data in JSON format.", "We provide data exports.", "The supplied values are ready."))
        check(!QuestionPresentation.dataRequest(answer) && QuestionPresentation.parse(answer,true)==null) { answer }
    val mislabeled = "I can provide the data in a format you can use.\n```json\n{\"type\":\"bar\",\"x\":[\"Q1\",\"Q2\"],\"series\":[{\"values\":[12]},{\"values\":[18]}]}\n```"
    val missingWithTemplate="Ho bisogno dei dati per gennaio, febbraio e marzo.\n- Fornisci i numeri?\n- Vuoi scegliere uno stile?\n```json\n{\"type\":\"bar\",\"x\":[\"Gennaio\",\"Febbraio\",\"Marzo\"],\"values\":[null,null,null]}\n```"
    check(QuestionPresentation.dataRequest(missingWithTemplate))
    check(UserQuestion.choices(QuestionPresentation.parse(missingWithTemplate,true)!!.arguments).size==3)
    check(QuestionPresentation.parse(missingWithTemplate.replace("null,null,null]","null,null,null"),true)!=null)
    check(QuestionPresentation.parse("```json\n{\"note\":\"I need data values\"}\n```",true)==null)
    for (menu in listOf("- Enter amounts?\n- Choose a chart?", "```json\n[\"One\",\"Two\"]\n```", "```json\n[\"A\",\"B\",\"C\",\"D\"]\n```")) {
        val call=QuestionPresentation.parse("Ho bisogno dei dati per gennaio, febbraio e marzo.\n$menu",true)!!
        check(UserQuestion.choices(call.arguments).size==3)
    }
    check(!QuestionPresentation.dataRequest(mislabeled) && QuestionPresentation.parse(mislabeled,true)==null)
    check(!VisualPresentation.hasShape(mislabeled.replace("```json","```chart"),"chart"))
    val dangling = "```diagram\n{\"nodes\":[{\"id\":\"pay\"},{\"id\":\"ship\"}],\"edges\":[{\"from\":\"pay\",\"to\":\"ship_ship\"}]}\n```"
    check(!VisualPresentation.hasShape(dangling,"diagram"))
    check(VisualPresentation.hasShape(dangling.replace("ship_ship","ship"),"diagram"))
    check(VisualPresentation.hasShape("```chart\n{\"type\":\"bar\",\"labels\":[\"A\",\"B\"],\"datasets\":[{\"data\":[2,null]}]}\n```","chart"))
    for (invalid in listOf(mislabeled,dangling)) ConversationFixture().use { fixture ->
        fixture.policy.configure(fixture.master,Channel.NATIVE,UserQuestion.NAME,Decision.ALLOW)
        fixture.answer = { _,parameters -> if(fixture.turns.size==1) invalid else {
            check("Correct the response format now" in parameters.turnNotes)
            if(invalid==dangling) dangling.replace("ship_ship","ship") else "```chart\n{\"type\":\"bar\",\"x\":[\"Q1\",\"Q2\"],\"series\":[{\"values\":[12,18]}]}\n```"
        } }
        val kind=if(invalid==dangling) "diagram" else "chart"
        val id=fixture.conversations.submit(fixture.first,GenerationRequest(listOf(ChatMessage("user","Draw a $kind using supplied data")),"fixture",GenerationParameters(512,0.0)),listOf(UserQuestion.NAME),retained=false)["id"] as String
        check(fixture.terminal(id).get("state").asString=="COMPLETED" && fixture.turns.size==2 && fixture.executions.get()==0)
    }
    check(!VisualPresentation.hasShape("```diagram\n[\"Order\",\"Pay\",\"Ship\"]\n```", "diagram"))
    val malformed = "```diagram\n{\"nodes\":[{\"id\":\"start\",\"label\":\"Order\"},\"edges\":[]}\n```"
    check(!VisualPresentation.hasShape(malformed,"diagram"))
    check(VisualPresentation.hasShape("```chart\n{\"type\":\"line\",\"x\":[\"A\"],\"y\":[2]}\n```", "chart"))
    for (bad in listOf("```text\n$observed\n```", "Choice?\n```json\n[1,2,3]\n```", "A?\nB?\n- a\n- b\n- c"))check(QuestionPresentation.parse(bad) == null)
    for (data in listOf(false, true)) ConversationFixture().use { fixture ->
        fixture.policy.configure(fixture.master, Channel.NATIVE, UserQuestion.NAME, Decision.ALLOW)
        fixture.answer = { messages, _ -> if (messages.none { it.role == "tool" }) if (data) missingWithTemplate else observed else if(data) "```chart\n{\"type\":\"bar\",\"x\":[\"A\"],\"series\":[{\"values\":[12]}]}\n```" else "Report finished using the free-text answer" }
        val id = fixture.conversations.submit(fixture.first, GenerationRequest(listOf(ChatMessage("user", if (data) "Draw a chart of my income" else "Prepare the report")),
            "fixture", GenerationParameters(512,0.0)), listOf(UserQuestion.NAME), retained=false)["id"] as String
        awaitConversationCheck { fixture.result(id)?.get("state")?.asString == "WAITING_USER" }
        val tool = fixture.result(id)!!.get("activeTool").asString
        check((fixture.broker.result(fixture.first,tool)!!["questionChoices"] as List<*>).size == 3)
        fixture.broker.answer(fixture.first,tool,"Custom free-text answer")
        check(fixture.terminal(id).get("state").asString == "COMPLETED")
        check(fixture.executions.get() == 0 && fixture.turns.size == 2)
    }
    ConversationFixture().use { fixture ->
        fixture.answer = { _, parameters -> if (fixture.turns.size==1) "Which style?\n- Code\n- Document\n- Other" else {
            check("Correct the response format now" in parameters.turnNotes)
            "```diagram\n{\"nodes\":[{\"id\":\"a\",\"label\":\"Order\"}],\"edges\":[]}\n```"
        } }
        val id=fixture.conversations.submit(fixture.first,GenerationRequest(listOf(ChatMessage("user","Draw a diagram: order, payment, shipping")),"fixture",GenerationParameters(256,0.0)),listOf("code.run"),retained=false)["id"] as String
        val result=fixture.terminal(id);check(result.get("state").asString=="COMPLETED");check(fixture.turns.size==2&&fixture.executions.get()==0)
        check(result.getAsJsonArray("events").count { it.asJsonObject.get("type").asString=="response_format_correction" }==1)
    }
    ConversationFixture().use { fixture ->
        fixture.answer = { _, _ -> if(fixture.turns.size==1) malformed else "```diagram\n{\"nodes\":[{\"id\":\"a\",\"label\":\"Order\"}],\"edges\":[]}\n```" }
        val id=fixture.conversations.submit(fixture.first,GenerationRequest(listOf(ChatMessage("user","Draw a diagram: order, payment")),"fixture",GenerationParameters(256,0.0)),listOf("code.run"),retained=false)["id"] as String
        check(fixture.terminal(id).get("state").asString=="COMPLETED");check(fixture.turns.size==2&&fixture.executions.get()==0)
    }
    ConversationFixture().use { fixture ->
        fixture.answer={ _,_->"The diagram has been created." }
        val id=fixture.conversations.submit(fixture.first,GenerationRequest(listOf(ChatMessage("user","Draw a diagram: order then payment")),"fixture",GenerationParameters(256,0.0)),listOf("code.run"),retained=false)["id"] as String
        val result=fixture.terminal(id)
        check(result["state"].asString=="FAILED" && result["output"].asString=="The diagram has been created.")
        check("No diagram was created" in result["error"].asString && fixture.turns.size==2 && fixture.executions.get()==0)
        check(result.getAsJsonArray("events").none { it.asJsonObject["type"].asString=="completed" })
    }
    ConversationFixture().use { fixture ->
        fixture.answer={ _,_->"```python\nprint('chart example')\n```" }
        val prompt="Write a Python script that draws a chart"
        check(VisualFormatting.kind(prompt)==null)
        check(VisualFormatting.kind("Draw a diagram of my program: input then output")=="diagram")
        val id=fixture.conversations.submit(fixture.first,GenerationRequest(listOf(ChatMessage("user",prompt)),"fixture",GenerationParameters(256,0.0)),listOf("code.run"),retained=false)["id"] as String
        check(fixture.terminal(id)["state"].asString=="COMPLETED" && fixture.turns.size==1 && fixture.executions.get()==0)
    }
    val contract=com.google.gson.JsonParser.parseString(java.io.File("test-fixtures/visual-contract.json").readText()).asJsonArray
    for (item in contract) {
        val test=item.asJsonObject;val kind=test["kind"].asString
        check(VisualPresentation.hasShape("```$kind\n${test.get("source")?.asString ?: test["spec"].toString()}\n```",kind)==test["valid"].asBoolean) { test["name"].asString }
    }
    println("Question presentation passed: policy-bound 3+1, one correction, explicit failed visuals, zero replay and shared renderer validation cases")
}
