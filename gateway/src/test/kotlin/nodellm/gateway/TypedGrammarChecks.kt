package nodellm.gateway

import nodellm.core.*

/**
 * Typed arguments emit their own value rules. Structural checks only: the GBNF is not executed on the host here, so acceptance
 * by the runtime is not claimed by this check (see docs/tool-calling.md).
 */
fun main() {
    val fetch = ModelToolCatalog.schemas.getValue("web.fetch")
    val search = ModelToolCatalog.schemas.getValue("web.search")
    val csv = CsvTool.schema
    val ask = UserQuestion.schema
    val integerRule = "\"-\"? [0-9]{1,18}"
    val qwenFetch = ToolCallGrammar.compile(ToolProtocols.QWEN_XML, listOf(fetch))!!
    check(integerRule in qwenFetch && "<parameter=offset>" in qwenFetch) { "integer value rule missing" }
    // Untyped tools keep the free value rule exactly as before.
    val qwenSearch = ToolCallGrammar.compile(ToolProtocols.QWEN_XML, listOf(search))!!
    check(" tc-value " in qwenSearch && integerRule !in qwenSearch) { "untyped value changed" }

    // A list argument needs the JSON string rules in the XML grammar, and they are appended only then.
    val minicpmAsk = ToolCallGrammar.compile(ToolProtocols.MINICPM_XML, listOf(ask))!!
    check("tc-json-char" in minicpmAsk && "\"[\"" in minicpmAsk) { "list rules missing" }
    check("tc-json-char" !in ToolCallGrammar.compile(ToolProtocols.MINICPM_XML, listOf(search))!!) { "json rules without a list" }

    // A choice emits its own alternatives, including the tab delimiter as an escaped character.
    val hermesCsv = ToolCallGrammar.compile(ToolProtocols.HERMES_JSON, listOf(csv))!!
    // Hermes values are JSON strings, so each alternative is the quoted JSON form of the choice.
    check(GbnfText.literal("\";\"") in hermesCsv && GbnfText.literal("\"\\t\"") in hermesCsv) { "delimiter alternatives missing" }
    // Hermes integers are JSON strings of digits: the quotes are part of the rule.
    val hermesFetch = ToolCallGrammar.compile(ToolProtocols.HERMES_JSON, listOf(fetch))!!
    check(integerRule in hermesFetch && GbnfText.literal("\"") in hermesFetch) { "hermes integer rule missing" }
    println("TypedGrammarChecks passed")
}
