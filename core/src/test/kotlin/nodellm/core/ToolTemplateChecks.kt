package nodellm.core

import com.google.gson.JsonParser
import java.io.File

/** Tool protocol detection: pinned hashes first, then template markers; ambiguous or unknown templates stay generic. */
fun main() {
    fun fixture(name: String): ByteArray = JsonParser.parseString(File("native/template-tests/fixtures/$name.json").readText())
        .asJsonObject["template"].asString.toByteArray()
    fun detect(template: ByteArray, fixed: Boolean = false) = ToolProtocols.detect(template, fixed)

    // Pinned templates keep their protocol and report the verified source.
    for ((name, protocol) in listOf("bonsai-2-2b" to ToolProtocols.QWEN_XML, "minicpm5-1b" to ToolProtocols.MINICPM_XML, "minicpm5-2b" to ToolProtocols.MINICPM_XML)) {
        val pinned = detect(fixture(name))
        check(pinned.protocol == protocol && pinned.source == ToolProtocolSource.VERIFIED_TEMPLATE) { "$name: $pinned" }
    }
    check(detect(fixture("bonsai-2-2b")).thinkingSupported && detect(fixture("bonsai-2-2b")).format == ToolCallFormat.QWEN_XML)

    // A one-byte change to a pinned template is no longer trusted, but its markers still select the native format.
    val edited = (String(fixture("bonsai-2-2b")) + " ").toByteArray()
    detect(edited).let { check(it.protocol == ToolProtocols.QWEN_XML && it.source == ToolProtocolSource.TEMPLATE_HEURISTIC) { "edited: $it" } }

    // Qwen3.5-2B upstream template (fixture records URL, revision and SHA-256): Qwen XML with thinking, not pinned.
    val qwen35 = JsonParser.parseString(File("native/template-tests/fixtures/qwen3.5-2b.json").readText()).asJsonObject
    val qwen35Bytes = qwen35["template"].asString.toByteArray()
    check(sha256(qwen35Bytes) == qwen35["templateSha256"].asString) { "qwen3.5-2b fixture hash does not match its template" }
    detect(qwen35Bytes).let {
        check(it.protocol == ToolProtocols.QWEN_XML && it.source == ToolProtocolSource.TEMPLATE_HEURISTIC && it.format == ToolCallFormat.QWEN_XML && it.thinkingSupported) { "qwen3.5-2b: $it" }
    }

    // Qwen3-0.6B uses Hermes JSON calls: the node parses them with the Hermes protocol (heuristic, not pinned).
    fixture("qwen3-0.6b").let { hermes ->
        detect(hermes).let {
            check(it.protocol == ToolProtocols.HERMES_JSON && it.source == ToolProtocolSource.TEMPLATE_HEURISTIC && it.format == ToolCallFormat.HERMES_JSON && it.thinkingSupported) { "hermes: $it" }
            check("Heuristic" in it.note)
        }
    }

    // Synthetic templates.
    val coderXml = "{% if tools %}<tools>{% for t in tools %}<function>{{ t.name }}</function>{% endfor %}</tools>" +
        "Call as <tool_call>\n<function=NAME>\n<parameter=ARG>\nVALUE\n</parameter>\n</function>\n</tool_call>{% if enable_thinking %}<think>{% endif %}"
    check(detect(coderXml.toByteArray()).let { it.protocol == ToolProtocols.QWEN_XML && it.thinkingSupported }) { "coder XML" }
    val granite = "{% for t in tools %}{{ t|tojson }}{% endfor %}<tool_call>\n[{\"name\": \"x\", \"arguments\": {}}]"
    check(detect(granite.toByteArray()).let { it.protocol == ToolProtocols.HERMES_JSON && it.format == ToolCallFormat.HERMES_JSON && !it.thinkingSupported }) { "granite-style" }
    val hermesSynthetic = "<tools>{{ tools|tojson }}</tools><tool_call>{\"name\": <function-name>, \"arguments\": <args-json-object>}</tool_call>"
    check(detect(hermesSynthetic.toByteArray()).format == ToolCallFormat.HERMES_JSON)
    val none = "{{ unknown template }}".toByteArray()
    check(detect(none).let { it.protocol == ToolProtocols.GENERIC && it.source == ToolProtocolSource.NODE_GENERIC && it.format == ToolCallFormat.NONE && !it.thinkingSupported })
    check(detect(none, true).let { it.protocol == null && it.source == ToolProtocolSource.NONE })
    // Mixed markers (both XML families) and partial markers are ambiguous: generic, never a guessed parser.
    val mixed = coderXml + "<function name=\"a\"><param name=\"b\">c</param></function>"
    check(detect(mixed.toByteArray()).let { it.format == ToolCallFormat.AMBIGUOUS && it.protocol == ToolProtocols.GENERIC })
    val partial = "<tool_call><function=only_name></function></tool_call>"
    check(detect(partial.toByteArray()).let { it.format == ToolCallFormat.AMBIGUOUS && it.protocol == ToolProtocols.GENERIC })
    // Fixed system prompts: a recognised native format still applies; an unrecognised one gets no tools.
    check(detect(coderXml.toByteArray(), true).protocol == ToolProtocols.QWEN_XML)
    check(detect(granite.toByteArray(), true).protocol == ToolProtocols.HERMES_JSON)
    check(detect(fixture("qwen3-0.6b"), true).protocol == ToolProtocols.HERMES_JSON)

    // SmolLM3 (Apache-2.0, fixture records repository, revision and SHA-256): tools rendered with `| string` and calls written
    // inside a Jinja string with escaped quotes. Not pinned: the heuristic reads it as Hermes JSON, with thinking.
    fixture("smollm3-3b").let { smol ->
        detect(smol).let {
            check(it.protocol == ToolProtocols.HERMES_JSON && it.source == ToolProtocolSource.TEMPLATE_HEURISTIC && it.format == ToolCallFormat.HERMES_JSON && it.thinkingSupported) { "smollm3: $it" }
        }
    }
    // Escaped quotes do not hide XML markers, and <function-name> (hyphen) is not the <function= marker.
    val escapedXml = "{{ tools | tojson }}<tool_call>{\\\"name\\\": x, \\\"arguments\\\": y}</tool_call><function=NAME><parameter=ARG>"
    check(detect(escapedXml.toByteArray()).format == ToolCallFormat.QWEN_XML) { "escaped XML marker" }
    val hyphenOnly = "{% for t in tools %}{{ t | string }}{% endfor %}<tool_call>{\"name\": <function-name>, \"arguments\": <args-json-object>}</tool_call>"
    check(ToolTemplateClassifier.classify(hyphenOnly).format == ToolCallFormat.HERMES_JSON) { "hyphen is not XML" }
    // Partial JSON markers (no tool serialization or call object) stay ambiguous.
    val partialJson = "<tool_call> the field \\\"arguments\\\" is optional</tool_call>"
    check(ToolTemplateClassifier.classify(partialJson).format == ToolCallFormat.AMBIGUOUS) { "partial JSON" }
    // A template offering XML calls by default and a JSON variant behind tool_call_format (Nanbeige 4.3 layout) is read as XML.
    val switchable = "{%- if tool_call_format == 'json' %}<tool_call>\n{\"name\": <function-name>, \"arguments\": <args-json-object>}\n</tool_call>" +
        "{%- else %}<tool_call>\n<function=example>\n<parameter=p>\nv\n</parameter>\n</function>\n</tool_call>{%- endif %}{{ tool | tojson }}" +
        "{%- if enable_thinking is defined and enable_thinking is false %}<think>\n\n</think>{%- else %}<think>\n{%- endif %}"
    ToolTemplateClassifier.classify(switchable).let { check(it.format == ToolCallFormat.QWEN_XML && it.thinkingSupported) { "switchable XML/JSON template: $it" } }
    // The web reads enum names from /api/capabilities; the JSON of the detection must carry them.
    val json = com.google.gson.Gson().toJson(detect(qwen35Bytes))
    check("\"TEMPLATE_HEURISTIC\"" in json && "\"QWEN_XML\"" in json) { json }
    println("Tool template checks passed: pinned hashes, Qwen XML and MiniCPM markers, Hermes JSON markers, ambiguous fallbacks, thinking flag, Qwen3.5-2B fixture")
}

private fun sha256(bytes: ByteArray): String = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
    .joinToString("") { "%02x".format(it.toInt() and 255) }
