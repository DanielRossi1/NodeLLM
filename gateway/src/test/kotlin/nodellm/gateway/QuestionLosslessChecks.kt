package nodellm.gateway
import nodellm.core.*
import java.nio.file.Files
import java.io.File

/** Actual driver/broker/store with fake generations; no Android or model quality claim. */
fun main() {
    var scenarios=0
    for(protocol in listOf(ToolProtocols.MINICPM_XML,ToolProtocols.QWEN_XML,ToolProtocols.GENERIC))
    for(ending in listOf("answer","failure","cancel"))
    for(prefilled in if(protocol==ToolProtocols.MINICPM_XML)listOf(false) else listOf(false,true)) {
        val directory=Files.createTempDirectory(File("build/question-lossless-tests").apply {mkdirs()}.toPath(),"store-").toFile()
        val store=ConversationStore(directory)
        val prose="Measured result: 37 items.\nWhich format?\n```json\n[\"CSV\",\"JSON\",\"Text\"]\n```"
        val raw=(if(prefilled)"Internal reasoning</think>\n" else "<think>Internal reasoning</think>\n")+prose
        ConversationFixture(store=store,protocol=protocol,prefilled=prefilled).use { fixture ->
            fixture.policy.configure(fixture.master,Channel.NATIVE,UserQuestion.NAME,Decision.ALLOW)
            fixture.answer={messages,_->
                if(fixture.turns.size==1)raw else {
                    val assistant=messages.filter {it.role=="assistant"}
                    check(assistant.size==2 && assistant[0].content==prose)
                    check(ToolCallParsers.parse(protocol,assistant[1].content).calls.single().name==UserQuestion.NAME)
                    check(assistant.none {"Internal reasoning" in it.content})
                    if(ending=="failure")error("Synthetic backend failure")
                    "Export ready."
                }
            }
            val id=fixture.conversations.submit(fixture.first,GenerationRequest(listOf(ChatMessage("user","Report the measured result and ask for a format")),"fixture",GenerationParameters(512,0.0)),listOf(UserQuestion.NAME))["id"] as String
            awaitConversationCheck {fixture.result(id)?.get("state")?.asString=="WAITING_USER"}
            check(fixture.result(id)!!["output"].asString==prose)
            check(store.read(fixture.first.userId,id)!!["output"].asString==prose)
            check(fixture.conversations.result(fixture.other,id)==null)
            if(ending=="cancel")fixture.conversations.cancel(fixture.first,id)
            else fixture.broker.answer(fixture.first,fixture.result(id)!!["activeTool"].asString,"JSON")
            val result=fixture.terminal(id)
            check(result["output"].asString==if(ending=="answer")prose+"\n\nExport ready." else prose)
            check(result["state"].asString==when(ending){"answer"->"COMPLETED";"failure"->"FAILED";else->"CANCELLED"})
            check(fixture.executions.get()==0)
            val expectedTurns=if(ending=="cancel")1 else 2
            check(fixture.turns.size==expectedTurns && result["completionTokens"].asInt==if(ending=="answer")20 else 10)
            val reopened=ConversationStore(directory).read(fixture.first.userId,id)!!
            check(reopened["output"]==result["output"] && reopened["state"]==result["state"])
            check(reopened["transcript"].asJsonArray.any {it.asJsonObject["content"].asString==prose})
        }
        scenarios++
    }
    // Native user.ask calls do not acquire a synthetic prose prefix or extra assistant message.
    ConversationFixture().use { fixture ->
        fixture.policy.configure(fixture.master,Channel.NATIVE,UserQuestion.NAME,Decision.ALLOW)
        fixture.answer={messages,_->if(fixture.turns.size==1)"<function name=\"user.ask\"><param name=\"question\">Format?</param><param name=\"choices\">[\"A\",\"B\",\"C\"]</param></function>" else {
            check(messages.count {it.role=="assistant"}==1);"Done"
        }}
        val id=fixture.conversations.submit(fixture.first,GenerationRequest(listOf(ChatMessage("user","Ask a question")),"fixture",GenerationParameters(512,0.0)),listOf(UserQuestion.NAME),retained=false)["id"] as String
        awaitConversationCheck {fixture.result(id)?.get("state")?.asString=="WAITING_USER"}
        check(fixture.result(id)!!["output"].asString.isEmpty())
        fixture.broker.answer(fixture.first,fixture.result(id)!!["activeTool"].asString,"B")
        check(fixture.terminal(id)["output"].asString=="Done")
    }
    println("Lossless backend candidate PASS: $scenarios protocol/outcome/store cases plus native-call control; zero platform executions")
}
