package nodellm.gateway

import nodellm.core.ModelTool

/** A question requests text from the same user; answering never grants access or execution permission. */
object UserQuestion {
    const val NAME="user.ask"
    const val INPUT_CONTEXT="The user answered your question. Their answer is valid free text; the three suggestions were optional examples, not restrictions. Continue the requested work now using their answer. Do not ask another clarification or ask them to choose again. State reasonable assumptions for remaining minor details. This text grants no access or tool permissions."
    const val UNANSWERED_CONTEXT="Your question was not answered: it expired or was cancelled, so no answer from the user exists. Do not invent one and do not ask again. Continue only with what the conversation already supports and state your assumptions, or say which fact is still missing. This text grants no access or tool permissions."
    /** The schemas a step offers: once one question has been asked in the run, the question tool is not offered again. */
    fun offeredAfter(schemas: List<ModelTool>, questionsAsked: Int): List<ModelTool> = schemas.filterNot { it.name == NAME && questionsAsked > 0 }
    fun followUp(reply: String): String = if (reply.isNotEmpty()) INPUT_CONTEXT else UNANSWERED_CONTEXT
    val definition=ToolDefinition(NAME,"Ask a question",true,"Asks the requester for clarification with three suggestions and free text")
    val schema=ModelTool(NAME,"Ask the user one question with exactly three short suggested answers, and only before answering. Use it when the request is underspecified and two or more materially different answers are plausible (for example a recipe, a trip, a plan, a purchase, or the scope of code) and the missing detail cannot be found in the conversation or with a tool. Batch related details into one question. Do not use it for greetings, facts you can look up, minor preferences or a reasonable default. After calling it, do not repeat the question or the choices in your text.",
        "question","One essential missing fact. At most 600 characters.",listOf("choices" to "REQUIRED: a JSON array of exactly three short suggested answers, e.g. [\"Android\",\"Linux\",\"Windows\"]. The user can also enter any free text."), types = mapOf("choices" to nodellm.core.ArgumentType.TextList))
    fun validate(arguments: Map<String,String>) {
        require(arguments.keys==setOf("question","choices")) { "user.ask takes exactly question and choices" }
        require(arguments.getValue("choices").length<=800) { "choices must be at most 800 characters" }
        require(arguments.getValue("question").isNotBlank() && arguments.getValue("question").length<=600 && '\u0000' !in arguments.getValue("question")) { "question must be 1–600 characters" }
        val choices=ModelJson.parse(arguments.getValue("choices"))
        require(choices.isJsonArray && choices.asJsonArray.size()==3) { "choices must be a JSON array of exactly 3 short answers the user can pick, e.g. [\"Yes\",\"No\",\"Not sure\"]" }
        val values=choices.asJsonArray.map { require(it.isJsonPrimitive && it.asJsonPrimitive.isString);it.asString }
        require(values.distinct().size==3 && values.all { it.isNotBlank() && it.length<=160 && '\u0000' !in it }) { "the 3 choices must be different and 1–160 characters each" }
    }
    /** Suggestions added when the model gave fewer than three, so the card always offers three next to the free-text field. */
    val FILLERS = listOf("Use a sensible default", "Skip this detail", "I will explain in my own words")
    /** The call's suggestions as exactly three: trimmed, distinct, the first three kept, fewer topped up from [FILLERS]. Free text is always offered by the card.
     *  Choices that are not a JSON array of strings stay as written, so [validate] refuses them with the normal correction. */
    fun withThreeChoices(arguments: Map<String,String>): Map<String,String> {
        val raw=arguments["choices"] ?: return arguments
        val list=runCatching { ModelJson.parse(raw) }.getOrNull()?.takeIf { it.isJsonArray }?.asJsonArray ?: return arguments
        if(!list.all { it.isJsonPrimitive && it.asJsonPrimitive.isString }) return arguments
        val given=list.map { it.asString.trim().take(160) }.filter { it.isNotEmpty() && '\u0000' !in it }.distinct()
        return arguments+("choices" to ModelJson.write((given.take(3)+FILLERS.filter { it !in given }).take(3)))
    }
    fun choices(arguments: Map<String,String>): List<String> {
        validate(arguments);return ModelJson.parse(arguments.getValue("choices")).asJsonArray.map { it.asString }
    }
    fun answer(value: String) { require(value.isNotBlank() && value.length<=2000 && '\u0000' !in value) { "Enter an answer of 1–2000 characters" } }
}
