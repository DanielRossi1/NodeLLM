package nodellm.gateway

import nodellm.core.*

fun main() {
    val identity=Identity("fixture","fixture",Role.USER,Scopes.user)
    val executor=object: ToolExecutor {
        override fun definitions()=emptyList<ToolDefinition>()
        override fun execute(tool: String,arguments: Map<String,String>,cancelled: ()->Boolean): ToolExecution=error("Questions never execute platform code")
    }
    ToolBroker(ToolPolicy(mapOf(UserQuestion.NAME to Decision.ALLOW)),executor,{true}).use { broker ->
        var mode="correct";var steps=0;var skipContext=""
        val backend=object: InferenceBackend {
            override val models=listOf(ModelCapabilities("fixture",true,tools=true,toolProtocol=ToolProtocols.MINICPM_XML))
            override fun generate(model: String,messages: List<ChatMessage>,parameters: GenerationParameters,cancelled: ()->Boolean,onText: (String)->Unit): GenerationOutcome {
                steps++;check(parameters.maximumTokens==100-(steps-1)*10)
                check(parameters.tools.isEmpty() == (mode!="missing" && mode!="extra" && steps==3))
                if(parameters.tools.isNotEmpty())check(parameters.skillContext.contains(ToolCallInstructions.CONTEXT))
                val text=when {
                    steps==1 || mode=="missing" -> "<function name=\"user.ask\"><param name=\"question\">Colour $steps?</param></function>"
                    mode=="extra" -> "<function name=\"user.ask\"><param name=\"question\">Colour?</param><param name=\"project\">foreign</param></function>"
                    steps==2 -> {
                        check(messages.last().role=="tool" && "No tool was executed" in messages.last().content && "choices" in messages.last().content)
                        "<function name=\"user.ask\"><param name=\"question\">Colour?</param><param name=\"choices\">[Red, Green, Blue]</param></function>"
                    }
                    mode=="skip" && steps==3 -> { skipContext=messages.last().content+"\n"+parameters.turnNotes;"Assumed Blue" }
                    else -> { check(UserQuestion.INPUT_CONTEXT in messages.last().content);"Violet" }
                }
                onText(text);return GenerationOutcome(FinishReason.STOP,20,10)
            }
            override fun close()=Unit
        }
        JobEngine(PriorityScheduler(QueuePolicy()),backend,{true}).use { jobs ->
            ConversationEngine(jobs,broker,{true},timeoutMillis=5000).use { conversations ->
                fun execute(): Map<*,*> {
                    steps=0
                    val run=conversations.submit(identity,GenerationRequest(listOf(ChatMessage("user","Ask a colour")),null,GenerationParameters(maximumTokens=100)),listOf(UserQuestion.NAME),false)
                    val id=run["id"] as String
                    awaitConversationCheck {
                        val state=conversations.result(identity,id) as Map<*,*>
                        (state["activeTool"] as? String)?.let { tool -> if(broker.result(identity,tool)?.get("state")=="WAITING_INPUT") { if(mode=="skip")broker.cancel(identity,tool) else broker.answer(identity,tool,"Violet") } }
                        state["state"] in ConversationRun.terminalStates
                    }
                    return conversations.result(identity,id) as Map<*,*>
                }
                val corrected=execute();check(corrected["state"]=="COMPLETED" && corrected["output"]=="Violet" && corrected["calls"]==1)
                val events=corrected["events"] as List<*>;check(events.count { (it as Map<*,*>)["type"]=="tool_start" }==1)
                mode="missing";val rejected=execute();check(rejected["state"]=="FAILED" && rejected["calls"]==0 && steps==2)
                mode="extra";val extra=execute();check(extra["state"]=="FAILED" && extra["calls"]==0 && steps==2)
                // Not now: the question is skipped on the node. The model continues, is told it went unanswered, and asks nothing more.
                mode="skip";val skipped=execute();check(skipped["state"]=="COMPLETED" && skipped["output"]=="Assumed Blue" && skipped["calls"]==1)
                check(UserQuestion.UNANSWERED_CONTEXT in skipContext && UserQuestion.INPUT_CONTEXT !in skipContext) { "A skipped question must not be reported as an answer" }
            }
        }
    }
    println("Argument correction passed: one missing-field explanation before execution, unchanged budgets/permissions, no unbounded retries or unknown arguments")
}
