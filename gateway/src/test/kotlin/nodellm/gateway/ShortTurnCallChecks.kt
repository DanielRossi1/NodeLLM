package nodellm.gateway

import nodellm.core.*

/**
 * a SHORT turn bans the call openings at sampling, but the Qwen parser still accepts "<function=" and a
 * blocked turn could run a call. The gateway must parse such a turn, refuse every call, and keep the text.
 */
fun main() {
    val call = "<tool_call><function=code.run><parameter=code>print(1)</parameter></function></tool_call>"
    val parsed = ToolCallParsers.parse(ToolProtocols.QWEN_XML, "Eseguo.\n$call")
    check(parsed.calls.size == 1) { "the Qwen call is parsed" }

    val blocked = ShortTurnCalls.refuse(parsed, blocked = true)
    check(blocked.calls.isEmpty()) { "a blocked turn runs no call" }
    check(ShortTurnCalls.REFUSAL in blocked.refusals) { "the refusal carries its reason" }
    check(blocked.text == parsed.text) { "the text of the turn is kept" }

    val allowed = ShortTurnCalls.refuse(parsed, blocked = false)
    check(allowed.calls == parsed.calls && allowed.refusals.isEmpty()) { "a STANDARD turn keeps its calls" }

    val bareFunction = ToolCallParsers.parse(ToolProtocols.QWEN_XML, "<function=code.run><parameter=code>print(1)</parameter></function>")
    check(ShortTurnCalls.refuse(bareFunction, blocked = true).calls.isEmpty()) { "an opening without the wrapper is refused too" }

    val prose = ModelTurn("Ciao!", emptyList())
    check(ShortTurnCalls.refuse(prose, blocked = true) == prose) { "a turn without calls is unchanged" }

    // The request decides the block, as the native prompt does: a greeting with tools offered is blocked, a request is not.
    val tools = listOf(ModelTool("code.execute", "Run code.", "code", "Code."))
    check(TurnComplexity.callsBlocked(listOf(ChatMessage("user", "ok")), GenerationParameters(tools = tools))) { "greeting turn is blocked" }
    check(!TurnComplexity.callsBlocked(listOf(ChatMessage("user", "Rifai la rinomina.")), GenerationParameters(tools = tools))) { "work turn is not blocked" }

    // a run's first turn keeps its class; a message injected later ends with a user role but must not unblock calls.
    val injected = listOf(ChatMessage("user", "ok"), ChatMessage("assistant", "Ciao!"), ChatMessage("user", "Rifai la rinomina."))
    check(!TurnComplexity.callsBlocked(injected, GenerationParameters(tools = tools))) { "without a pin the latest message decides" }
    check(TurnComplexity.callsBlocked(injected, GenerationParameters(tools = tools, turnWeight = TurnWeight.SHORT))) { "a pinned SHORT turn stays blocked" }

    println("Short turn call checks passed: calls parsed from a blocked turn are refused and not executed; text and STANDARD turns are unchanged")
}
