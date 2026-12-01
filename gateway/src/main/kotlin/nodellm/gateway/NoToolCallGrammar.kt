package nodellm.gateway

import nodellm.core.ToolProtocols

/**
 * Structured grammar for a step that may not open a tool call (a SHORT turn, or a closed step): one answer of any text that contains
 * none of the protocol's call openings. The openings are [ToolProtocols.callOpenings], the same list the native prompt bans at sampling,
 * so the logit ban (single-token openings) and this grammar (any tokenization) refuse the same text. The answer must not be empty.
 * An optional reasoning block is accepted by the native wrapper (structured-grammar.cpp), so it is not constrained here.
 */
internal object NoToolCallGrammar {
    /** The GBNF body defining `answer`, or null when the protocol has no call opening (nothing to refuse). */
    fun compile(protocol: String?): String? {
        val openings = ToolProtocols.callOpenings(protocol)
        if (openings.isEmpty()) return null
        return ToolCallRules.avoidRules("tc-na", "answer", openings, nonEmpty = true)
    }
}
