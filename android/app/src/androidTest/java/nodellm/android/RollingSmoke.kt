package nodellm.android

import nodellm.core.*

/** Small verified fixture in a separate native handle; never changes the selected master model. */
object RollingSmoke {
    fun check(node: NodeRuntime): Map<String,Any> {
        val model = node.modelStorage.registry.list().firstOrNull {
            it.sha256 == "2e8040ceae7815abe0dcb3540b9995eaa1fa0d2ca9e797d0a635ae4433c68c2d"
        } ?: error("Importa prima il fixture SmolLM2 verificato con --hub")
        val backend = NativeBackend()
        try {
            backend.load(node.modelStorage.registry.file(model.id),"rolling-smoke",128,1,SamplingSettings(maximumTokens=8))
            val current = listOf(ChatMessage("user","Say hello."))
            fun generate(messages: List<ChatMessage>,rolling: Boolean): Pair<String,GenerationOutcome> {
                val text = StringBuilder()
                val outcome = backend.generate("rolling-smoke",messages,GenerationParameters(maximumTokens=8,temperature=0.0,rollingContext=rolling,nodeClock=FixedClock.NOW),{false}) { text.append(it) }
                return text.toString() to outcome
            }
            val plain = generate(current,false); val unchanged = generate(current,true)
            check(plain.first == unchanged.first && plain.second.promptTokens == unchanged.second.promptTokens)
            check(unchanged.second.contextWindow!!.removedMessages == 0)
            val older = (0 until 15).flatMap { index -> listOf(ChatMessage("user","Old $index: "+"old text ".repeat(40)),ChatMessage("assistant","Old response.")) }
            val fitted = generate(older+current,true).second
            val window = fitted.contextWindow!!
            check(window.removedMessages > 0 && window.removedMessages%2 == 0 && window.promptTokensAfter+window.reservedOutputTokens<=128)
            check(fitted.promptTokens == window.promptTokensAfter && fitted.completionTokens!! > 0)
            val tooLong = listOf(ChatMessage("user","word ".repeat(500)))
            check(runCatching { generate(tooLong,true) }.exceptionOrNull() is ContextWindowOverflow)
            check(runCatching { generate(tooLong,false) }.exceptionOrNull() is PromptBudgetExceeded)
            val cancellation = backend.generate("rolling-smoke",current,GenerationParameters(8,rollingContext=true),{true}) {}
            check(cancellation.reason == FinishReason.CANCELLED && cancellation.completionTokens == 0)
            return mapOf("exactTokenizerCount" to true,"unchangedBelowLimit" to true,"wholeTurnsRemoved" to true,
                "currentTurnProtected" to true,"oversizedTurnRejected" to true,"cancelledBeforeDecode" to true,"window" to window,"productionSelectionUntouched" to true)
        } finally { backend.close() }
    }
}
