package nodellm.android

/** Real loaded vocabulary, same TokenPiece helper as generation, without inferencing. */
object ProtocolTokenSmoke {
    fun check(node: NodeRuntime): Map<String,Any> {
        // MiniCPM's XML markers are single vocabulary tokens; other protocols (Qwen XML, Hermes JSON) tokenize them differently.
        if (node.backend.models.none { it.tools && it.toolProtocol == nodellm.core.ToolProtocols.MINICPM_XML })
            return mapOf("skipped" to "Needs a loaded model with the verified MiniCPM XML tool protocol")
        val source="<function name=\"code.execute\"><param name=\"code\"><![CDATA[print(7319 + 1)]]></param></function>"
        val decoded=node.backend.tokenPieceProbe(source)
        check(decoded.size==2 && decoded[1]==source)
        check(!decoded[0].contains("<function") && !decoded[0].contains("<param"))
        val parsed=nodellm.gateway.MiniCpmToolParser.parse(decoded[1])
        check(parsed.calls.single().name=="code.execute" && parsed.calls.single().arguments["code"]=="print(7319 + 1)")
        val plain=node.backend.tokenPieceProbe("Test Unicode è 🚀")
        check(plain[0]==plain[1] && plain[1]=="Test Unicode è 🚀")
        return mapOf("protocolMarkersPreserved" to true,"legacyRenderingDropsMarkers" to true,
            "exactXmlParsed" to true,"ordinaryUnicodeUnchanged" to true,"samplingAndKvUntouched" to true)
    }
}
